"""Bounded local diagnostics. Reports are exported only at the user's request."""
from contextvars import ContextVar
from datetime import datetime, timedelta, timezone
from pathlib import Path
from logging.handlers import RotatingFileHandler
import ctypes
import hashlib
import importlib.metadata
import json
import locale
import logging
import os
import platform
import re
import shutil
import sys
import tempfile
import threading
import uuid
import zipfile

VERSION = '1.1.1'
SESSION = uuid.uuid4().hex[:12]
OPERATION = ContextVar('craft_operation', default='')
_LOCK = threading.RLock()
_HANDLERS = {}
_PATHS = {str(Path.home()): '<用户目录>'}
LEVELS = {'DEBUG': 10, 'INFO': 20, 'WARN': 30, 'ERROR': 40}
MAX_EXPORT = 50 * 1024 * 1024


def now():
    return datetime.now().astimezone().isoformat(timespec='milliseconds')


def register_paths(*paths):
    with _LOCK:
        for path in paths:
            if path:
                _PATHS.setdefault(str(path), '<本地目录' + str(len(_PATHS)) + '>')


def redact(value):
    text = str(value)
    with _LOCK:
        paths = sorted(_PATHS.items(), key=lambda item: -len(item[0]))
    for path, label in paths:
        text = re.sub(re.escape(path), lambda match: label, text, flags=re.I)
        text = re.sub(re.escape(path.replace('\\', '/')), lambda match: label, text, flags=re.I)
        text = re.sub(re.escape(path.replace('\\', '\\\\')), lambda match: label, text, flags=re.I)
    text = re.sub(r'(?i)(/(?:[0-9a-f]{32})/)', '/<会话令牌>/', text)
    text = re.sub(r'(?i)(bearer\s+)[A-Za-z0-9._~-]+', r'\1<已隐藏>', text)
    text = re.sub(
        r'''(?ix)(["']?(?:password|passwd|pwd|token|access_token|refresh_token|authorization|cookie|api_key|secret|密码|令牌)["']?\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s&,;\}\]]+)''',
        r'\1<已隐藏>', text)
    text = re.sub(r'(?<!\d)(?:\+?86[- ]?)?1[3-9]\d{9}(?!\d)', '<手机号>', text)
    text = re.sub(r'(?<!\d)\d{17}[0-9Xx](?!\d)', '<证件号码>', text)
    return re.sub(r'(?<!\d)\d{16,19}(?!\d)', '<长号码>', text)


def safe(value, key=''):
    if re.search(r'password|passwd|token|cookie|authorization|secret|api.key|密码', key, re.I):
        return '<已隐藏>'
    if isinstance(value, dict):
        return {str(k): safe(v, str(k)) for k, v in value.items()}
    if isinstance(value, (list, tuple)):
        return [safe(v) for v in value[:100]]
    if isinstance(value, str):
        if value.startswith('data:'):
            return {'type': 'data-url', 'characters': len(value)}
        return redact(value)
    if value is None or isinstance(value, (int, float, bool)):
        return value
    return redact(value)


def record(folder, message, level='ERROR', module='app', code='E_OPERATION', context=None, error=None):
    """Return a unique event ID and preserve chained exception tracebacks."""
    import traceback
    event_id = uuid.uuid4().hex[:12]
    entry = dict(time=now(), level=level, event_id=event_id, session_id=SESSION,
                 operation_id=OPERATION.get(), module=module,
                 thread=threading.current_thread().name, code=code,
                 message=str(message), context=context or {})
    if error is not None:
        entry['error_type'] = type(error).__name__
        entry['traceback'] = ''.join(traceback.format_exception(type(error), error, error.__traceback__))
        entry['os_error'] = getattr(error, 'winerror', None) or getattr(error, 'errno', None)
    try:
        folder = Path(folder)
        with _LOCK:
            folder.mkdir(parents=True, exist_ok=True)
            key = str(folder.resolve())
            if key not in _HANDLERS:
                handler = RotatingFileHandler(folder/'app.log', maxBytes=2*1024*1024,
                                              backupCount=5, encoding='utf8')
                handler.setFormatter(logging.Formatter('%(message)s'))
                _HANDLERS[key] = handler
            payload = json.dumps(safe(entry), ensure_ascii=False)
            _HANDLERS[key].emit(logging.makeLogRecord(dict(msg=payload, levelno=20)))
    except OSError:
        pass
    return event_id


def begin(folder, module, context=None):
    token = OPERATION.set(uuid.uuid4().hex[:12])
    record(folder, '开始操作', 'INFO', module, 'I_START', context)
    return token


def finish(folder, module, token, context=None):
    record(folder, '结束操作', 'INFO', module, 'I_END', context)
    OPERATION.reset(token)


def lifecycle(folder, clean=False):
    marker = Path(folder)/'session-state.json'
    previous = {}
    if marker.is_file():
        try:
            previous = json.loads(marker.read_text(encoding='utf8'))
        except (OSError, ValueError):
            pass
    if not clean:
        record(folder, '程序启动', 'WARN' if previous and not previous.get('clean') else 'INFO',
               'lifecycle', 'W_UNCLEAN' if previous and not previous.get('clean') else 'I_STARTUP',
               dict(previous_session=previous))
    state = dict(session_id=SESSION, time=now(), clean=clean,
                 last_clean_exit=now() if clean else previous.get('last_clean_exit'))
    tmp = marker.with_suffix('.tmp')
    tmp.write_text(json.dumps(state), encoding='utf8')
    os.replace(tmp, marker)


def hardware():
    info = dict(cpu=platform.processor(), logical_cpus=os.cpu_count())
    if os.name == 'nt':
        class Memory(ctypes.Structure):
            _fields_ = [('length', ctypes.c_ulong), ('load', ctypes.c_ulong),
                        *[(name, ctypes.c_ulonglong) for name in
                          ('total', 'available', 'page_total', 'page_available',
                           'virtual_total', 'virtual_available', 'extended')]]
        memory = Memory()
        memory.length = ctypes.sizeof(memory)
        if ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(memory)):
            info.update(memory_total=memory.total, memory_available=memory.available)
    return info


def runtime_versions():
    result = {}
    for module, package in [('webview', 'pywebview'), ('UnityPy', 'UnityPy'), ('PIL', 'Pillow'),
                            ('numpy', 'numpy'), ('cv2', 'opencv-python'), ('lz4', 'lz4')]:
        try:
            result[package] = importlib.metadata.version(package)
        except importlib.metadata.PackageNotFoundError:
            result[package] = getattr(sys.modules.get(module), '__version__', '未提供版本信息')
    if os.name == 'nt':
        import winreg
        for hive in (winreg.HKEY_CURRENT_USER, winreg.HKEY_LOCAL_MACHINE):
            for flags in (winreg.KEY_WOW64_32KEY, winreg.KEY_WOW64_64KEY):
                try:
                    with winreg.OpenKey(hive, r'SOFTWARE\Microsoft\EdgeUpdate\Clients', 0, winreg.KEY_READ | flags) as clients:
                        for i in range(winreg.QueryInfoKey(clients)[0]):
                            with winreg.OpenKey(clients, winreg.EnumKey(clients, i)) as client:
                                name = winreg.QueryValueEx(client, 'name')[0]
                                if 'webview' in name.lower():
                                    result['WebView2'] = winreg.QueryValueEx(client, 'pv')[0]
                except OSError:
                    pass
    return result


def file_version(path):
    if os.name != 'nt':
        return None
    version=ctypes.windll.version
    length=version.GetFileVersionInfoSizeW(str(path),None)
    if not length:
        return None
    data=ctypes.create_string_buffer(length)
    if not version.GetFileVersionInfoW(str(path),0,length,data):
        return None
    pointer=ctypes.c_void_p()
    size=ctypes.c_uint()
    if not version.VerQueryValueW(data,'\\',ctypes.byref(pointer),ctypes.byref(size)):
        return None
    words=ctypes.cast(pointer,ctypes.POINTER(ctypes.c_uint32))
    high,low=words[2],words[3]
    return '.'.join(map(str,(high>>16,high&65535,low>>16,low&65535)))


def environment(w, browser=None):
    config = w.settings()
    register_paths(w.DATA, w.P, config.get('path'), *config.get('previous', []))
    executable = Path(sys.executable)
    build = hashlib.sha256(executable.read_bytes()).hexdigest() if getattr(sys, 'frozen', False) else hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
    disk = {}
    for label, path in [('data', w.DATA), ('game', w.P), ('backup', Path(config['path']))]:
        if path:
            try:
                usage = shutil.disk_usage(path)
                disk[label] = dict(total=usage.total, free=usage.free)
            except OSError as error:
                disk[label] = dict(error=redact(error))
    master = w.assets.get(w.MASTER) if w.P else None
    game_versions={}
    if w.P:
        for file in list(w.P.parent.parent.glob('*.exe'))[:8]:
            game_versions[file.name]=file_version(file)
    dotnet=None
    if 'System' in sys.modules:
        dotnet=str(sys.modules['System'].Environment.Version)
    return safe(dict(app='影之工坊', version=VERSION, server=getattr(w,'SERVER','cn'), build_sha256=build, time=now(),
                     session_id=SESSION, os=platform.platform(), architecture=platform.machine(),
                     locale=locale.getlocale(), timezone=str(datetime.now().astimezone().tzinfo),
                     python=platform.python_version(), dotnet=dotnet, dependencies=runtime_versions(),
                     hardware=hardware(), disks=disk, settings=config, browser=browser or {},
                     installation=str(executable.parent), portable=True,
                     administrator=bool(ctypes.windll.shell32.IsUserAnAdmin()) if os.name=='nt' else False,
                     game=dict(loaded=w.P is not None, executable_versions=game_versions, cards=len(w.cards), stages=w.stages.ids,
                               master_sha256=hashlib.sha256(master[0].read_bytes()).hexdigest() if master else None)))


def preview(w):
    cfg = w.settings()
    register_paths(w.DATA, w.P, cfg.get('path'), *cfg.get('previous', []))
    files = [p.name for p in w.DATA.glob('app.log*') if p.is_file()]
    samples=[]
    current=w.DATA/'app.log'
    if current.is_file():
        with _LOCK:
            for line in current.read_text(encoding='utf8',errors='replace').splitlines()[-25:]:
                try:samples.append(safe(json.loads(line)))
                except ValueError:pass
    return dict(recent_records=samples, files=sorted(files)+['env.json', 'settings.json', 'session-state.json',
                                    '问题描述.txt', 'manifest.txt'],
                note='保存诊断 ZIP 到本机。包含最近 7 天操作与错误、脱敏配置、运行环境和已有启动错误。最多 50 MiB。')


def filename():
    return '影之工坊-v1.1.1-' + datetime.now().strftime('%Y%m%d-%H%M%S') + '-' + SESSION + '.zip'


def export(w, target, description='', minimum='DEBUG', browser=None):
    if minimum not in LEVELS:
        raise ValueError('无效的日志级别')
    env = environment(w, browser)
    files = {}
    cutoff = datetime.now(timezone.utc) - timedelta(days=7)
    used = 0
    # Read complete JSON records, newest first, then restore chronological order.
    rows = []
    with _LOCK:
        for handler in _HANDLERS.values():
            handler.flush()
        for path in [w.DATA/'app.log', *[w.DATA/('app.log.'+str(i)) for i in range(1,6)]]:
            if not path.is_file():
                continue
            for line in reversed(path.read_text(encoding='utf8', errors='replace').splitlines()):
                try:
                    row = json.loads(line)
                    if datetime.fromisoformat(row['time']) < cutoff or LEVELS.get(row['level'],0) < LEVELS[minimum]:
                        continue
                except (ValueError, KeyError, TypeError):
                    continue
                clean = json.dumps(safe(row), ensure_ascii=False)
                used += len(clean.encode('utf8'))
                if used <= 24*1024*1024:
                    rows.append(clean)
    files['app.log'] = ('\n'.join(reversed(rows))+'\n').encode('utf8')
    legacy = [(w.DATA/name, 'legacy/'+name) for name in ('resource-errors.log','desktop-errors.log')]
    legacy.append((Path(os.environ.get('LOCALAPPDATA',str(Path.home())))/'SZBCraft/startup-error.log',
                   'crash/startup-error.log'))
    for path, name in legacy:
        if path.is_file():
            with path.open('rb') as source:
                size = path.stat().st_size
                source.seek(max(0,size-4_000_000))
                data = source.read()
            prefix = '旧格式日志，最多保留末尾 4MB。开头可能是历史堆栈片段。\n' if size > 4_000_000 else ''
            files[name] = (prefix+redact(data.decode('utf8',errors='replace'))).encode('utf8')
    files['env.json'] = json.dumps(env, ensure_ascii=False, indent=2).encode('utf8')
    files['settings.json'] = json.dumps(safe(w.settings()), ensure_ascii=False, indent=2).encode('utf8')
    state = w.DATA/'session-state.json'
    if state.is_file():
        files['session-state.json'] = redact(state.read_text(encoding='utf8')).encode('utf8')
    files['问题描述.txt'] = redact(description[:8000]).encode('utf8')
    manifest = dict(app='影之工坊', version=VERSION, time=now(), session_id=SESSION,
                    minimum_level=minimum, retention_days=7, limit_bytes=MAX_EXPORT,
                    files=[dict(name=n, bytes=len(b), sha256=hashlib.sha256(b).hexdigest()) for n,b in files.items()])
    files['manifest.txt'] = json.dumps(manifest,ensure_ascii=False,indent=2).encode('utf8')
    if sum(map(len,files.values())) > MAX_EXPORT:
        raise ValueError('诊断报告超过 50 MiB，请提高最低日志级别后重试')
    handle, name = tempfile.mkstemp(prefix='craft-report-',suffix='.zip',dir=target.parent)
    os.close(handle)
    temporary = Path(name)
    try:
        with zipfile.ZipFile(temporary,'w',zipfile.ZIP_DEFLATED) as package:
            for name, data in files.items():
                package.writestr(name,data)
        os.replace(temporary,target)
    finally:
        temporary.unlink(missing_ok=True)
