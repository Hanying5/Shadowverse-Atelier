package com.atelier.android;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.text.*;
import android.view.*;
import android.widget.*;
import android.webkit.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.zip.*;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final int GAME=1,OUTPUT=2,IMAGE=3,VOICE=4,NAMES=5,BACKUP=6,STAGE_IMAGE=7,DIAGNOSTICS=8;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private MasterTable master;
    private android.os.IBinder gameReader;
    private ProgressDialog loading;
    private Dialog guideDialog;
    private Diagnostics diagnostics;
    private Uri lastConfigurationExport;
    private CardBackups persistentBackups;
    private final Set<Long> appliedOwners=new HashSet<>();
    private void refreshAppliedOwners(){
        appliedOwners.clear();try{JSONObject index=new AppliedResources(channelFiles()).index();for(Iterator<String> it=index.keys();it.hasNext();){long owner=Long.parseLong(index.getJSONObject(it.next()).getString("owner"));if(owner>0)appliedOwners.add(owner);}JSONObject names=editJournal().read().optJSONObject("names");if(names!=null)for(Iterator<String> it=names.keys();it.hasNext();)appliedOwners.add(Long.parseLong(it.next()));}catch(Exception e){if(diagnostics!=null)diagnostics.record("WARN","config",e.getMessage(),e);}
    }
    private void invalidateTextures(Collection<String> hashes){File[] files=getCacheDir().listFiles();if(files==null)return;for(File file:files)for(String hash:hashes)if(file.getName().startsWith("web-thumb-"+channelCacheTag()+hash+"-")||file.getName().startsWith("thumb-"+channelCacheTag()+hash+"-")){file.delete();break;}}
    private String channelCacheTag(){return sourceTree!=null&&GameDirectories.bili(sourceTree.getPath())?"bili-":"";}
    private File channelFiles(){
        File root=GameDirectories.stateDirectory(getFilesDir(),sourceTree==null?null:sourceTree.getPath());
        if(!root.isDirectory()&&!root.mkdirs())throw new IllegalStateException("无法创建当前渠道的数据目录");
        return root;
    }
    private EditJournal editJournal(){return new EditJournal(channelFiles());}
    private String pendingGamePath;
    private Runnable afterShizuku;
    private boolean readerBinding;
    private String diagnosticDescription="";
    private final rikka.shizuku.Shizuku.OnBinderReceivedListener binderReady=()->{if(master==null&&afterShizuku==null&&!this.busy&&!readerBinding&&!prefs().getString("source","").isEmpty())connectGamePath(prefs().getString("gameDirectory",GAME_DIRECTORY),true);};
    private static final String GAME_DIRECTORY=GameDirectories.OFFICIAL;
    private final rikka.shizuku.Shizuku.UserServiceArgs readerArgs=new rikka.shizuku.Shizuku.UserServiceArgs(
        new ComponentName("com.atelier.android",GameReadService.class.getName())).daemon(false).processNameSuffix("game_reader").version(5);
    private final android.os.Handler lookupUi=new android.os.Handler(android.os.Looper.getMainLooper());
    private ServiceConnection readerConnection;
    private ProgressDialog lookupProgress;
    private int scanToken;
    private boolean scanning;
    private void lookupMessage(String message){
        if(lookupProgress==null){
            lookupProgress=new ProgressDialog(this);
            lookupProgress.setIndeterminate(true);
            lookupProgress.setCancelable(false);
        }
        lookupProgress.setMessage(message);
        if(!lookupProgress.isShowing())lookupProgress.show();
    }
    private void closeLookup(){
        lookupUi.removeCallbacksAndMessages(null);
        if(lookupProgress!=null){lookupProgress.dismiss();lookupProgress=null;}
    }
    private void detachReader(){
        ServiceConnection old=readerConnection;
        readerConnection=null;readerBinding=false;gameReader=null;
        if(old!=null)try{rikka.shizuku.Shizuku.unbindUserService(readerArgs,old,false);}catch(Exception ignored){}
    }
    private void lookupFailed(Exception e){
        closeLookup();afterShizuku=null;pendingGamePath=null;
        if(scanning){scanning=false;scanToken++;busy=false;updateControls();}
        detachReader();
        if(!isFinishing()&&!isDestroyed())error(e);
    }
    private void readerReady(){
        readerBinding=false;closeLookup();
        diagnostics.record("INFO","shizuku","读取服务已连接",null);
        Runnable next=afterShizuku;afterShizuku=null;
        String path=pendingGamePath;pendingGamePath=null;
        if(next!=null)next.run();
        else if(path!=null)load(Uri.fromFile(new File(path)));
    }
    private final rikka.shizuku.Shizuku.OnRequestPermissionResultListener shizukuPermission=(code,result)->{
        if(code!=410||readerBinding||(afterShizuku==null&&pendingGamePath==null))return;
        if(result==android.content.pm.PackageManager.PERMISSION_GRANTED)bindGameReader();
        else lookupFailed(new IOException("未获得 Shizuku 授权，尚未读取游戏目录"));
    };
    private void bindGameReader(){
        if(readerBinding)return;
        if(gameReader!=null&&gameReader.isBinderAlive()){readerReady();return;}
        detachReader();readerBinding=true;
        if(lookupProgress!=null)lookupMessage("正在连接 Shizuku 读取服务…");
        lookupUi.removeCallbacksAndMessages(null);
        readerConnection=new ServiceConnection(){
            public void onServiceConnected(ComponentName name,android.os.IBinder binder){
                if(readerConnection!=this||!readerBinding)return;
                if(binder==null||!binder.isBinderAlive()){onServiceDisconnected(name);return;}
                gameReader=binder;readerReady();
            }
            public void onServiceDisconnected(ComponentName name){
                if(readerConnection!=this)return;
                diagnostics.record("WARN","shizuku","读取服务断开",null);
                if(readerBinding||scanning)lookupFailed(new IOException("读取服务已断开，请重新点击自动查找。"));
                else detachReader();
            }
        };
        lookupUi.postDelayed(()->{if(readerBinding)lookupFailed(new IOException("连接读取服务超时。请确认 Shizuku 已授权影之工坊，重新点击自动查找。若仍超时，请重启 Shizuku。"));},12000);
        try{rikka.shizuku.Shizuku.bindUserService(readerArgs,readerConnection);}
        catch(Exception e){lookupFailed(e);}
    }
    private void connectGamePath(String path,boolean elevated){
        if(busy||readerBinding)return;
        pendingGamePath=path;
        if(!elevated){pendingGamePath=null;load(Uri.fromFile(new File(path)));return;}
        try{
            if(!rikka.shizuku.Shizuku.pingBinder())throw new IOException("请先启动 Shizuku，再返回工坊点击读取");
            if(rikka.shizuku.Shizuku.checkSelfPermission()==android.content.pm.PackageManager.PERMISSION_GRANTED)bindGameReader();
            else rikka.shizuku.Shizuku.requestPermission(410);
        }catch(Exception e){error(e);}
    }
    private void gamePathDialog(boolean elevated){
        EditText input=new EditText(this);input.setSingleLine();input.setText(prefs().getString("gameDirectory",GAME_DIRECTORY));
        LinearLayout panel=stack();panel.setPadding(dp(20),0,dp(20),0);panel.addView(text(elevated?"通过 Shizuku 只读访问游戏资源":"直接读取设备上的游戏 files 目录",15));panel.addView(input);
        new AlertDialog.Builder(this).setTitle("游戏目录").setView(panel).setNegativeButton("取消",null).setPositiveButton("读取",(d,w)->{
            String path=input.getText().toString().trim();if(!path.startsWith("/storage/")){error(new IOException("请输入设备上的完整游戏目录"));return;}
            prefs().edit().putString("gameDirectory",path).putBoolean("useShizuku",elevated).apply();connectGamePath(path,elevated);
        }).show();
    }
    private InputStream resourceInput(Uri tree,String relative)throws IOException{
        if("file".equals(tree.getScheme())){
            File file=new File(Objects.requireNonNull(tree.getPath()),relative);
            if(file.canRead())return new FileInputStream(file);
            if(gameReader==null||!gameReader.isBinderAlive())throw new IOException("游戏目录受到系统限制。请在设置中选择 Shizuku 读取并授权。");
            android.os.Parcel data=android.os.Parcel.obtain(),reply=android.os.Parcel.obtain();
            try{
                data.writeInterfaceToken(GameReadService.TOKEN);data.writeString(file.getPath());
                if(!gameReader.transact(1,data,reply,0))throw new IOException("Shizuku 资源读取服务不兼容");
                reply.readException();
                android.os.ParcelFileDescriptor fd=android.os.ParcelFileDescriptor.CREATOR.createFromParcel(reply);
                return new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd);
            }catch(Exception e){throw new IOException("无法读取 "+relative+"："+e.getMessage(),e);}
            finally{data.recycle();reply.recycle();}
        }
        String parent=DocumentsContract.getTreeDocumentId(tree);Uri doc=null;
        for(String part:relative.split("/")){doc=child(tree,parent,part);parent=DocumentsContract.getDocumentId(doc);}
        return getContentResolver().openInputStream(doc);
    }

    static native boolean decodeWem(String source,String books,String output);
    private Asset voiceAsset;
    private int voiceIndex;
    private android.media.MediaPlayer player;
    private File playing;
    private void stopAudio(){
        if(player!=null){player.release();player=null;}
        if(playing!=null){playing.delete();playing=null;}
    }
    @Override protected void onStart(){super.onStart();if(diagnostics!=null)diagnostics.foreground(true);}
    @Override protected void onResume(){super.onResume();if(home!=null&&!inWorkspace)home.onResume();if(libraryWeb!=null)libraryWeb.onResume();}
    @Override protected void onPause(){if(home!=null)home.onPause();if(libraryWeb!=null)libraryWeb.onPause();super.onPause();}
    @Override protected void onStop(){if(diagnostics!=null)diagnostics.foreground(false);super.onStop();stopAudio();}
    // Keep nonstandard mod containers read-only. Never feed a fallback picture into writes.
    private android.graphics.Bitmap previewBitmap(Asset asset,boolean original)throws Exception{
        byte[] raw=original?originalResource(asset.path):current(asset);
        if(raw.length<8)throw new IOException("贴图文件不完整");
        if(raw[0]!='U'||raw[1]!='n'){
            android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();
            options.inJustDecodeBounds=true;
            android.graphics.BitmapFactory.decodeByteArray(raw,0,raw.length,options);
            if(options.outWidth<1||options.outHeight<1||(long)options.outWidth*options.outHeight>64000000)
                throw new IOException("无法识别 MOD 图片");
            options.inJustDecodeBounds=false;options.inSampleSize=1;
            while(Math.max(options.outWidth,options.outHeight)/options.inSampleSize>2048)options.inSampleSize*=2;
            android.graphics.Bitmap image=android.graphics.BitmapFactory.decodeByteArray(raw,0,raw.length,options);
            if(image==null)throw new IOException("MOD 图片不完整");
            return image;
        }
        byte[] key=assetKey();
        TextureBundle.crypt(raw,key,asset.seed);
        TextureBundle texture;
        try{texture=new TextureBundle(raw,asset.texture());}
        catch(IOException|RuntimeException first){
            TextureBundle.crypt(raw,key,asset.seed);
            try{texture=new TextureBundle(raw,asset.texture());}
            catch(IOException|RuntimeException second){first.addSuppressed(second);throw first;}
        }
        return texture.bitmap();
    }
    private byte[] current(Asset asset)throws IOException{
        File file=staged.get(asset.hash);
        return file==null?readAsset(asset):java.nio.file.Files.readAllBytes(file.toPath());
    }
    private Asset voiceAsset(long card){
        String id=master.voices.get(card);if(id==null)return null;
        String prefix="sound/Android/d/Japanese(JP)/";
        Asset pack=assets.get(prefix+id+".pck");
        return pack==null?assets.get(prefix+"dx_"+id+".pck"):pack;
    }
    private void selectVoice(Asset asset){
        if(busy)return;
        busy=true;updateControls();
        worker.execute(()->{
            try{
                VoiceBank bank=new VoiceBank(current(asset));
                if(bank.clips.isEmpty())throw new IOException("此语音包中没有独立 WEM 音轨");
                String[] titles=new String[bank.clips.size()];
                for(int i=0;i<titles.length;i++)titles[i]="语音 "+(i+1)+" · "+bank.clips.get(i).id;
                runOnUiThread(()->{busy=false;updateControls();
                    new AlertDialog.Builder(this).setTitle("动作语音").setItems(titles,(d,n)->{
                        voiceAsset=asset;voiceIndex=n;
                        new AlertDialog.Builder(this).setTitle(titles[n]).setItems(new String[]{"试听","替换音频 / WEM"},(dlg,action)->{
                            if(action==0)playClip(bank.clip(n));else{
                                selectFile("*/*",VOICE);
                            }
                        }).setNegativeButton("取消",null).show();
                    }).setNegativeButton("关闭",null).show();
                });
            }catch(Exception e){runOnUiThread(()->{busy=false;updateControls();error(e);});}
        });
    }
    private void playClip(byte[] wem){
        stopAudio();busy=true;updateControls();
        worker.execute(()->{
            File source=null,ogg=null;
            try{
                System.loadLibrary("atelier_voice");
                File books=new File(getCacheDir(),"packed_codebooks_aoTuV_603.bin");
                try(InputStream in=getAssets().open(books.getName());OutputStream out=new FileOutputStream(books)){copy(in,out);}
                source=File.createTempFile("clip-",".wem",getCacheDir());ogg=File.createTempFile("clip-",".ogg",getCacheDir());
                java.nio.file.Files.write(source.toPath(),wem);
                if(!decodeWem(source.toString(),books.toString(),ogg.toString()))throw new IOException("无法解码此音轨");
                File result=ogg;
                runOnUiThread(()->{
                    busy=false;updateControls();if(!inWorkspace||isFinishing()){result.delete();return;}
                    try{
                        stopAudio();playing=result;player=new android.media.MediaPlayer();player.setDataSource(result.getPath());
                        player.setOnPreparedListener(android.media.MediaPlayer::start);
                        player.setOnCompletionListener(mp->stopAudio());
                        player.setOnErrorListener((mp,a,b)->{stopAudio();error(new IOException("系统播放器无法播放此音轨"));return true;});
                        player.prepareAsync();
                    }catch(Exception e){stopAudio();error(e);}
                });
            }catch(Exception|UnsatisfiedLinkError e){if(ogg!=null)ogg.delete();runOnUiThread(()->{busy=false;updateControls();error(new IOException(e));});}
            finally{if(source!=null)source.delete();}
        });
    }
    private void stageVoice(Uri file){stageVoice(file,100);}
    private void stageVoice(Uri file,int percent){
        if(busy||voiceAsset==null)return;
        Asset asset=voiceAsset;int n=voiceIndex;long owner=selected;
        WebView page=libraryWeb;
        LibraryBridge bridge=activeBridge;
        busy=true;updateControls();
        worker.execute(()->{
            File draft=null;
            try{
                VoiceBank bank=new VoiceBank(current(asset));
                // Keep the unamplified source for repeat adjustments, including recovery from mute.
                byte[] base=file==null?bridge.voiceSource.clip(n):bank.clip(n);
                byte[] replacement=AudioEncoder.replacement(this,file,base,percent);
                VoiceBank refreshed=file!=null&&bridge!=null&&bridge.voiceSource!=null
                    ?new VoiceBank(bridge.voiceSource.replace(n,replacement)):null;
                byte[] next=bank.replace(n,replacement);
                draft=File.createTempFile("voice-",".pck",getCacheDir());java.nio.file.Files.write(draft.toPath(),next);
                File ready=draft;
                runOnUiThread(()->{
                    File last=staged.put(asset.hash,ready);if(last!=null)last.delete();
                    busy=false;
                    boolean live=page!=null&&page==libraryWeb&&owner==selected&&bridge!=null&&bridge.voiceSource!=null;
                    if(live&&refreshed!=null)bridge.voiceSource=refreshed;
                    recordFieldChange(owner,!live);
                    if(live)page.evaluateJavascript("voiceSaved("+n+","+percent+","+(file!=null)+")",null);
                });
            }catch(Exception|UnsatisfiedLinkError e){if(draft!=null)draft.delete();runOnUiThread(()->{
                busy=false;updateControls();
                if(page!=null&&page==libraryWeb)page.evaluateJavascript("voiceFailed("+n+")",null);
                error(new IOException(e));
            });}
        });
    }
    private Uri sourceTree;
    private Asset pickingAsset;
    private final Map<String,Asset> assets=new HashMap<>();
    private final Map<String,List<String>> resourceDependencies=new HashMap<>();
    private long selectedHome;
    private int selectedStage;
    private StageResources.Ref cachedSkyShader;
    private String cachedSkyHash="";
    private final Map<String,File> staged=new LinkedHashMap<>();
    private static class Asset {
        final String path,hash;
        final long seed;
        Asset(String path,String hash,long seed){this.path=path;this.hash=hash;this.seed=seed;}
        String texture(){return path.substring(path.lastIndexOf('/')+1);}
    }
    private byte[] readAsset(Asset asset)throws IOException{
        try(InputStream in=resourceInput(sourceTree,"dat/"+asset.hash.substring(0,2)+"/"+asset.hash)){
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();copy(in,bytes);return bytes.toByteArray();
        }
    }
    private byte[] assetKey()throws IOException{
        try(InputStream in=getAssets().open("bundle.bin")){
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();copy(in,bytes);return bytes.toByteArray();
        }
    }
    private void chooseTexture(){
        if(busy)return;
        String base=master.artwork.get(selected);
        if(base==null)return;
        List<Asset> choices=new ArrayList<>();
        List<String> labels=new ArrayList<>();
        String prefix=base.endsWith("00")?base.substring(0,base.length()-2):null;
        Set<String> numbers=new TreeSet<>();numbers.add(base);
        String evo=evolvedArt(selected);
        if(evo!=null)numbers.add(evo);
        if(prefix!=null){
            for(String path:assets.keySet()){
                String start="Card/Header/log_"+prefix;
                if(path.startsWith(start)&&path.substring(start.length()).matches("[0-9]{2}"))numbers.add(path.substring("Card/Header/log_".length()));
            }
        }
        for(String number:numbers){
            String title=number.equals(base)?"进化前":number.equals(evo)||prefix!=null&&number.equals(prefix+"01")?"进化后":"异画 "+number.substring(Math.max(0,number.length()-2));
            String[] paths={"Assets/_Wizard2Resources/Card/Textures/"+number,"Card/Header/log_"+number,"Card/IconCrest/CRT_"+number,"UI/Emblem/utx_tex_em_"+number};
            String[] kinds={"卡面","横幅","纹章","信仰"};
            for(int i=0;i<paths.length;i++)if(assets.containsKey(paths[i])){
                choices.add(assets.get(paths[i]));labels.add(title+" · "+kinds[i]);
            }
        }
        if(choices.isEmpty()){error(new IOException("此卡没有可独立替换的贴图"));return;}
        new AlertDialog.Builder(this).setTitle("选择要替换的贴图").setItems(labels.toArray(new String[0]),(dialog,which)->{
            previewTexture(choices.get(which),labels.get(which));
        }).setNegativeButton("取消",null).show();
    }
    private void previewTexture(Asset asset,String title){
        if(busy)return;
        busy=true;updateControls();File draft=staged.get(asset.hash);
        worker.execute(()->{
            try{
                byte[] data=draft==null?readAsset(asset):java.nio.file.Files.readAllBytes(draft.toPath());
                TextureBundle.crypt(data,assetKey(),asset.seed);
                TextureBundle texture=new TextureBundle(data,asset.texture());
                runOnUiThread(()->{
                    busy=false;updateControls();if(isFinishing()||!inWorkspace)return;
                    float aspect=asset.path.startsWith("Battle/")?740f/416:asset.path.startsWith("Card/Header/")?5f:(asset.path.startsWith("Card/IconCrest/")||asset.path.startsWith("UI/Emblem/"))?1f:.828f;
                    LinearLayout panel=stack();
                    TextView message=text("",14);
                    TextureView preview=new TextureView(this,texture,aspect,message::setText);
                    int h=Math.min(dp(420),(int)(getResources().getDisplayMetrics().heightPixels*.48));
                    panel.addView(preview,new LinearLayout.LayoutParams(-1,h));panel.addView(message);
                    AlertDialog dialog=new AlertDialog.Builder(this).setTitle(title).setView(panel)
                        .setPositiveButton("选择图片",(d,w)->{
                            pickingAsset=asset;selectFile("image/*",IMAGE);
                        }).setNegativeButton("关闭",null).create();
                    if(!asset.path.startsWith("Assets/")&&!asset.path.startsWith("Battle/"))dialog.setButton(AlertDialog.BUTTON_NEUTRAL,"使用卡面",(d,w)->chooseCropSource(asset));
                    dialog.setOnDismissListener(d->preview.onPause());dialog.show();
                });
            }catch(Exception e){runOnUiThread(()->{busy=false;updateControls();error(e);});}
        });
    }
    private byte[] packBitmap(android.graphics.Bitmap src,TextureBundle bundle,byte[] key,Asset asset)throws IOException{
                android.graphics.Bitmap scaled=android.graphics.Bitmap.createScaledBitmap(src,bundle.width,bundle.height,true);
                byte[] rgba=new byte[bundle.width*bundle.height*4];int[] row=new int[bundle.width];int pos=0;
                for(int y=bundle.height-1;y>=0;y--){
                    scaled.getPixels(row,0,bundle.width,0,y,bundle.width,1);
                    for(int color:row){rgba[pos++]=(byte)(color>>>16);rgba[pos++]=(byte)(color>>>8);rgba[pos++]=(byte)color;rgba[pos++]=(byte)(color>>>24);}
                }
                if(scaled!=src)scaled.recycle();byte[] packed=bundle.replace(rgba);TextureBundle.crypt(packed,key,asset.seed);
                return packed;
    }
    private void chooseCropSource(Asset target){
        String base=master.artwork.get(selected);if(base==null)return;
        String code=target.texture().replaceFirst("^(log_|CRT_|utx_tex_em_)","");
        List<Asset> faces=new ArrayList<>();
        if(target.path.startsWith("Card/Header/")){
            Asset face=assets.get("Assets/_Wizard2Resources/Card/Textures/"+code);if(face!=null)faces.add(face);
        }else{
            String group=code.matches("[0-9]+")&&code.length()>=2?code:base;
            Asset before=assets.get("Assets/_Wizard2Resources/Card/Textures/"+group);if(before!=null)faces.add(before);
            if(master.types.getOrDefault(selected,0)==1){
                String after=group.equals(base)?master.artwork.get(master.evolved.get(selected)):null;
                if(after==null||after.equals(group))after=String.format(Locale.ROOT,"%0"+group.length()+"d",Long.parseLong(group)+1);
                Asset evolved=assets.get("Assets/_Wizard2Resources/Card/Textures/"+after);if(evolved!=null)faces.add(evolved);
            }
        }
        if(faces.isEmpty()){error(new IOException("资源目录缺少对应卡面"));return;}
        if(faces.size()==1)openCrop(target,faces.get(0),null);
        else new AlertDialog.Builder(this).setTitle("使用卡面").setItems(new String[]{"进化前","进化后"},(d,n)->openCrop(target,faces.get(n),null)).setNegativeButton("取消",null).show();
    }
    private void stageImage(Uri uri){
        Asset asset=pickingAsset;pickingAsset=null;if(asset!=null)openCrop(asset,null,uri);
    }
    private void openCrop(Asset asset,Asset face,Uri uri){
        if(busy)return;
        long card=asset.path.startsWith("Battle/")?0:selected;busy=true;updateControls();
        worker.execute(()->{
            try{
                byte[] key=assetKey();
                TextureBundle bundle=texture(asset,key);
                android.graphics.Bitmap src;
                if(face!=null)src=texture(face,key).bitmap();
                else{
                    android.graphics.BitmapFactory.Options opts=new android.graphics.BitmapFactory.Options();opts.inJustDecodeBounds=true;
                    try(InputStream in=getContentResolver().openInputStream(uri)){android.graphics.BitmapFactory.decodeStream(in,null,opts);}
                    if(opts.outWidth<=0||opts.outHeight<=0)throw new IOException("无法读取图片");
                    opts.inJustDecodeBounds=false;opts.inSampleSize=1;
                    while(opts.outWidth/opts.inSampleSize>4096||opts.outHeight/opts.inSampleSize>4096)opts.inSampleSize*=2;
                    try(InputStream in=getContentResolver().openInputStream(uri)){src=android.graphics.BitmapFactory.decodeStream(in,null,opts);}
                }
                if(src==null)throw new IOException("无法解码图片");
                boolean full=asset.path.startsWith("Assets/")||asset.path.startsWith("Battle/");
                android.graphics.Bitmap mask=null;
                if(!full){
                    byte[] raw=readAsset(asset);TextureBundle.crypt(raw,key,asset.seed);mask=new TextureBundle(raw,asset.texture()).bitmap();
                }
                android.graphics.Bitmap originalMask=mask;
                runOnUiThread(()->{
                    busy=false;updateControls();
                    ArtCropView crop=new ArtCropView(this,src,originalMask,full?(asset.path.startsWith("Battle/")?740f/416:.828f):asset.path.startsWith("Card/Header/")?5f:1f,face==null?(float)src.getWidth()/src.getHeight():.828f);
                    LinearLayout panel=stack();
                    panel.addView(crop,new LinearLayout.LayoutParams(-1,Math.min(dp(400),(int)(getResources().getDisplayMetrics().heightPixels*.43))));
                    SeekBar zoom=new SeekBar(this);zoom.setMax(350);zoom.setProgress(50);panel.addView(zoom);
                    zoom.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                        public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}
                        public void onProgressChanged(SeekBar b,int value,boolean user){crop.setZoom(.5f+value/100f);}
                    });
                    panel.addView(button("重置位置",()->{crop.reset();zoom.setProgress(50);}));
                    new AlertDialog.Builder(this).setTitle("拖动图片调整取景").setView(panel).setNegativeButton("取消",null)
                        .setPositiveButton("确定",(d,w)->{
                            android.graphics.Bitmap result=crop.result(bundle.width,bundle.height);
                            busy=true;updateControls();worker.execute(()->{
                                Map<String,File> batch=new LinkedHashMap<>();
                                try{
                                    byte[] packed=packBitmap(result,bundle,key,asset);File draft=File.createTempFile("mod-",".dat",getCacheDir());batch.put(asset.hash,draft);java.nio.file.Files.write(draft.toPath(),packed);
                                    syncLayerCopies(asset,result,key,batch);
                                    runOnUiThread(()->{for(Map.Entry<String,File> entry:batch.entrySet()){File last=staged.put(entry.getKey(),entry.getValue());if(last!=null)last.delete();}busy=false;recordFieldChange(card);});
                                }catch(Exception e){for(File file:batch.values())file.delete();runOnUiThread(()->{busy=false;updateControls();error(e);});}finally{result.recycle();}
                            });
                        }).setOnDismissListener(d->{src.recycle();if(originalMask!=null)originalMask.recycle();}).show();
                });
            }catch(Exception|UnsatisfiedLinkError e){runOnUiThread(()->{busy=false;updateControls();error(new IOException(e));});}
        });
    }
    private void recordApplied(AppliedResources store,String name,long seed,long owner,InputStream input)throws Exception{
        store.record(name,seed,owner,input);if(!name.startsWith("sound/"))return;
        VoiceBank before=new VoiceBank(originalResource(name));JSONObject row=store.index().getJSONObject(name);VoiceBank after=new VoiceBank(java.nio.file.Files.readAllBytes(store.blob(row).toPath()));org.json.JSONArray changedMedia=new org.json.JSONArray();
        Map<Long,Integer> original=new HashMap<>();for(int i=0;i<before.clips.size();i++)original.put(before.clips.get(i).id,i);
        for(int i=0;i<after.clips.size();i++){Integer previous=original.get(after.clips.get(i).id);if(previous==null||!Arrays.equals(before.clip(previous),after.clip(i)))changedMedia.put(Long.toString(after.clips.get(i).id));}store.metadata(name,"media",changedMedia);
    }
    private List<Asset> layerCopies(String name){
        List<Asset> copies=new ArrayList<>();if(!name.startsWith("Assets/_Wizard2Resources/Card/Textures/")||!name.endsWith("_front")&&!name.endsWith("_back"))return copies;
        for(Map.Entry<String,List<String>> entry:resourceDependencies.entrySet())if(entry.getKey().startsWith("Card/Materials/")&&entry.getValue().contains(name)){Asset low=assets.get("Card/MaterialsLow/"+entry.getKey().substring(entry.getKey().lastIndexOf('/')+1));if(low!=null)copies.add(low);}return copies;
    }
    private void syncLayerCopies(Asset source,android.graphics.Bitmap image,byte[] key,Map<String,File> batch)throws Exception{
        for(Asset low:layerCopies(source.path)){byte[] bytes=current(low);TextureBundle.crypt(bytes,key,low.seed);byte[] packed=LayerTextures.replace(bytes,source.texture(),image);TextureBundle.crypt(packed,key,low.seed);File file=File.createTempFile("layer-low-",".dat",getCacheDir());batch.put(low.hash,file);java.nio.file.Files.write(file.toPath(),packed);}
    }
    private String resourceHash="",lastQuery="";
    private long selected;
    private int page,cardType;
    private boolean modifiedOnly,alternateOnly;
    private final Map<String,SortedSet<String>> alternates=new HashMap<>();
    private void indexAlternates(){
        alternates.clear();
        for(String path:assets.keySet()){
            if(!path.startsWith("Card/Header/log_"))continue;
            String number=path.substring("Card/Header/log_".length());
            if(!number.matches("[0-9]{3,}"))continue;
            int suffix=Integer.parseInt(number.substring(number.length()-2));
            if(suffix<2||suffix%2!=0)continue;
            String prefix=number.substring(0,number.length()-2);
            if(!assets.containsKey("Assets/_Wizard2Resources/Card/Textures/"+number))continue;
            if(assets.containsKey("Card/Header/log_"+prefix+"01")&&!assets.containsKey("Card/Header/log_"+prefix+String.format(Locale.ROOT,"%02d",suffix+1)))continue;
            alternates.computeIfAbsent(prefix+"00",k->new TreeSet<>()).add(number);
        }
    }
    private void indexStyleAlternates(){
        if(master==null)return;for(long card:master.styleArt.keySet()){String base=master.artwork.get(card);if(base==null)continue;for(String art:master.styleArt.get(card))if(!art.equals(base)&&(assets.containsKey("Assets/_Wizard2Resources/Card/Textures/"+art)||assets.containsKey("Card/Materials/"+art+"_M")))alternates.computeIfAbsent(base,k->new TreeSet<>()).add(art);}
    }
    private String variantArt(long card,int group)throws IOException{
        String base=master.artwork.get(card);if(group==0)return base;String prefix=base.substring(0,base.length()-2);SortedSet<Integer> suffixes=new TreeSet<>();Set<String> known=new HashSet<>();known.add(base);int highest=0;
        for(String path:assets.keySet())if(path.startsWith("Card/Header/log_"+prefix)){String value=path.substring(("Card/Header/log_"+prefix).length());if(value.matches("[0-9]{2}"))suffixes.add(Integer.parseInt(value));}
        for(int n:suffixes)if(n>=2&&n%2==0&&(!suffixes.contains(1)||suffixes.contains(n+1))){String art=prefix+String.format(Locale.ROOT,"%02d",n);if(!assets.containsKey("Assets/_Wizard2Resources/Card/Textures/"+art)&&!assets.containsKey("Card/Materials/"+art+"_M"))continue;known.add(art);highest=Math.max(highest,n/2);if(group==n/2)return art;}
        for(String art:master.styleArt.getOrDefault(card,Collections.emptyList()))if(!known.contains(art)){known.add(art);if(++highest==group)return art;}throw new IOException("当前卡牌缺少异画组 "+group);
    }
    private String beforeArt(String art){
        if(master!=null)for(String candidate:master.styleArt.getOrDefault(selected,Collections.emptyList()))if(candidate.equals(art)||Long.toString(Long.parseLong(candidate)+1).equals(art))return candidate;
        return art.substring(0,art.length()-2)+String.format(Locale.ROOT,"%02d",Integer.parseInt(art.substring(art.length()-2))/2*2);
    }
    private String evolvedArt(long card){if(master.types.getOrDefault(card,0)!=1)return null;String art=master.artwork.get(card);if(art!=null&&art.endsWith("00")){String after=art.substring(0,art.length()-2)+"01";if(assets.containsKey("Assets/_Wizard2Resources/Card/Textures/"+after)||assets.containsKey("Card/Materials/"+after+"_M")||assets.containsKey("Assets/_Wizard2Resources/Card/Textures/"+after+"_front"))return after;}return master.artwork.get(master.evolved.get(card));}
    private void pickAlternate(long card){
        if(busy)return;
        String base=master.artwork.get(card);
        List<String> groups=new ArrayList<>(alternates.getOrDefault(base,new TreeSet<>()));if(groups.isEmpty())return;
        String[] titles=new String[groups.size()];
        for(int i=0;i<titles.length;i++)titles[i]="异画 · "+groups.get(i);
        if(groups.size()==1)checkAlternate(card,base,groups.get(0));
        else {
            ScrollView scroll=new ScrollView(this);LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);scroll.addView(list);
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle("选择异画").setView(scroll).setNegativeButton("取消",null).create();
            for(String art:groups){LinearLayout row=new LinearLayout(this);row.setPadding(dp(12),dp(8),dp(12),dp(8));android.widget.ImageView image=new android.widget.ImageView(this);image.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);row.addView(image,new LinearLayout.LayoutParams(dp(110),dp(145)));row.addView(text("异画"+(groups.indexOf(art)+1),16));list.addView(row);row.setOnClickListener(v->{dialog.dismiss();checkAlternate(card,base,art);});
                worker.execute(()->{try{Asset a=assets.get("Assets/_Wizard2Resources/Card/Textures/"+art);if(a==null)a=assets.get("Card/Materials/"+art+"_M");android.graphics.Bitmap bitmap=texture(a,assetKey()).bitmap();runOnUiThread(()->image.setImageBitmap(bitmap));}catch(Exception e){diagnostics.record("WARN","alternate-preview",art,e);}});
            }dialog.show();
        }
    }
    private TextureBundle texture(Asset asset,byte[] key)throws IOException{
        byte[] data=current(asset);TextureBundle.crypt(data,key,asset.seed);return new TextureBundle(data,asset.texture());
    }
    private HomeResources.Source currentSource(){return new HomeResources.Source(){public byte[] original(String name)throws Exception{Asset a=assets.get(name);if(a==null)throw new IOException("缺少资源 "+name);return current(a);}public List<String> dependencies(String name){return resourceDependencies.getOrDefault(name,Collections.emptyList());}public long seed(String name)throws Exception{return assets.get(name).seed;}public byte[] key()throws Exception{return assetKey();}};}
    private FoilPreview foilModel(String art,String mode)throws Exception{
        String resource=mode.startsWith("common")?FoilPreview.COMMON:premiumMaterial(art);HomeResources.Source source=mode.equals("current")?currentSource():homeSource();
        byte[] bytes=MaterialResources.replacement(source,resource,resource,null);TextureBundle.crypt(bytes,assetKey(),assets.get(resource).seed);FoilPreview model=new FoilPreview(bytes);if(mode.startsWith("common"))model.preset(mode);return model;
    }
    private void stageFoil(String art,String mode){
        diagnostics.record("INFO","foil","样式更改 art="+art+"; mode="+mode,null);
        if(busy)return;busy=true;long owner=selected;worker.execute(()->{Map<String,File> batch=new LinkedHashMap<>();try{
            if(!mode.equals("original")&&!mode.equals("common")&&!mode.equals("common:frost")&&!mode.equals("common:silk"))throw new IOException("闪卡样式无效");
            String target=premiumMaterial(art);Asset face=assets.get("Assets/_Wizard2Resources/Card/Textures/"+art);if(face==null)throw new IOException("此卡图没有独立主图，暂不可改用通用效果");
            for(String quality:new String[]{"Card/Materials/","Card/MaterialsLow/"}){String name=quality+target.substring(target.lastIndexOf('/')+1);Asset asset=assets.get(name);if(asset==null)continue;byte[] bytes;
                if(mode.equals("original"))bytes=originalResource(name);
                else{bytes=MaterialResources.replacement(homeSource(),name,FoilPreview.COMMON,texture(face,assetKey()));TextureBundle.crypt(bytes,assetKey(),asset.seed);FoilPreview model=new FoilPreview(bytes);model.preset(mode);bytes=model.encode();TextureBundle.crypt(bytes,assetKey(),asset.seed);}
                File file=File.createTempFile("foil-edit-",".dat",getCacheDir());batch.put(asset.hash,file);java.nio.file.Files.write(file.toPath(),bytes);
            }
            if(batch.isEmpty())throw new IOException("没有可修改的闪卡材质");runOnUiThread(()->{for(Map.Entry<String,File> e:batch.entrySet()){File old=staged.put(e.getKey(),e.getValue());if(old!=null)old.delete();}busy=false;recordFieldChange(owner);});
        }catch(Exception e){for(File f:batch.values())f.delete();runOnUiThread(()->{busy=false;error(e);});}});
    }

    private String premiumMaterial(String art){return "Card/Materials/"+master.premiumArt.getOrDefault(art,Long.toString(Long.parseLong(art)+10))+"_M";}
    private boolean materialEffects(String name)throws Exception{Asset asset=assets.get(name);if(asset==null)return false;byte[] bytes=originalResource(name),key=assetKey();if(MaterialResources.hasEffect(bytes,key,asset.seed))return true;Asset common=assets.get(FoilPreview.COMMON);return common!=null&&!MaterialResources.shaderKey(bytes,key,asset.seed).equals(MaterialResources.shaderKey(originalResource(FoilPreview.COMMON),key,common.seed));}

    private void checkAlternate(long card,String base,String alternate){
        if(busy)return;busy=true;worker.execute(()->{try{
            boolean missing=false;int states=master.types.getOrDefault(card,0)==1?2:1;
            for(int i=0;i<states;i++){String src=Long.toString(Long.parseLong(alternate)+i),dst=Long.toString(Long.parseLong(base)+i);if(assets.containsKey(premiumMaterial(dst))&&!materialEffects(premiumMaterial(src)))missing=true;}
            final boolean ask=missing;runOnUiThread(()->{busy=false;if(ask)new AlertDialog.Builder(this).setTitle("此异画缺少专用闪卡特效").setMessage("是否使用通用闪卡特效？将使用花影鎏金的原生材质样式，并将主图替换为所选异画。普通卡面照常替换。").setPositiveButton("使用通用特效",(d,w)->stageAlternate(card,base,alternate,true)).setNeutralButton("仅替换普通卡面",(d,w)->stageAlternate(card,base,alternate,false)).setNegativeButton("取消",null).show();else stageAlternate(card,base,alternate,true);});
        }catch(Exception e){runOnUiThread(()->{busy=false;error(e);});}});
    }
    private void stageAlternate(long card,String base,String alternate,boolean generic){
        busy=true;updateControls();worker.execute(()->{
            Map<String,File> batch=new LinkedHashMap<>();
            try{
                String prefix=base.substring(0,base.length()-2);
                String before=alternate;
                boolean follower=master.types.getOrDefault(card,0)==1;
                float[][] coords=new float[3][];
                if(follower)for(int i=0;i<3;i++){
                    master.field(card,i,false);coords[i]=master.resourceField(master.resourceForArt.getOrDefault(before,Long.valueOf(before)),i,false);
                    for(float v:coords[i])if(!Float.isFinite(v)||Math.abs(v)>10)throw new IOException("异画取景参数无效");
                    if(coords[i][0]<=0||coords[i][1]<=0)throw new IOException("异画取景范围无效");
                }
                byte[] key=assetKey();
                for(int i=0;i<(follower?2:1);i++){
                    String src=i==0?alternate:Long.toString(Long.parseLong(alternate)+i);
                    String dst=prefix+String.format(Locale.ROOT,"%02d",i);
                    for(String part:new String[]{"Assets/_Wizard2Resources/Card/Textures/","Card/Header/log_","Card/IconCrest/CRT_","UI/Emblem/utx_tex_em_"}){
                        Asset donor=assets.get(part+src),target=assets.get(part+dst);
                        if(donor==null&&part.endsWith("Textures/"))donor=assets.get("Card/Materials/"+src+"_M");
                        if(target==null||donor==null){
                            if(part.endsWith("Textures/"))throw new IOException("缺少可独立替换的卡面："+src);
                            continue;
                        }
                        byte[] packed=texture(target,key).transplant(texture(donor,key));TextureBundle.crypt(packed,key,target.seed);
                        File draft=File.createTempFile("alternate-",".dat",getCacheDir());batch.put(target.hash,draft);
                        java.nio.file.Files.write(draft.toPath(),packed);
                    }
                    Asset sourceFace=assets.get("Assets/_Wizard2Resources/Card/Textures/"+src);if(sourceFace==null)sourceFace=assets.get("Card/Materials/"+src+"_M");
                    if(sourceFace!=null){String sourceMaterial=premiumMaterial(src),targetMaterial=premiumMaterial(dst);boolean effect=materialEffects(sourceMaterial);
                        if(effect||generic)for(String quality:new String[]{"Card/Materials/","Card/MaterialsLow/"}){String targetName=quality+targetMaterial.substring(targetMaterial.lastIndexOf('/')+1);Asset target=assets.get(targetName);if(target==null)continue;String donorName=effect?quality+sourceMaterial.substring(sourceMaterial.lastIndexOf('/')+1):FoilPreview.COMMON;if(!assets.containsKey(donorName))donorName=effect?sourceMaterial:targetMaterial;if(!materialEffects(donorName))continue;
                            byte[] packed=MaterialResources.replacement(homeSource(),targetName,donorName,texture(sourceFace,key));if(!effect){TextureBundle.crypt(packed,key,target.seed);FoilPreview model=new FoilPreview(packed);model.preset("common");packed=model.encode();TextureBundle.crypt(packed,key,target.seed);}File draft=File.createTempFile("foil-",".dat",getCacheDir());batch.put(target.hash,draft);java.nio.file.Files.write(draft.toPath(),packed);
                        }
                    }
                }
                Asset targetVoice=voiceAsset(card);String voiceId=master.artVoices.get(alternate);
                if(targetVoice!=null&&voiceId!=null){String language="sound/Android/d/Japanese(JP)/";Asset donorVoice=assets.get(language+voiceId+".pck");if(donorVoice==null)donorVoice=assets.get(language+"dx_"+voiceId+".pck");
                    if(donorVoice!=null){
                        VoiceBank donorBank=new VoiceBank(current(donorVoice));byte[] output=current(targetVoice);Map<Integer,String> from=donorBank.labels(master.artEvents.getOrDefault(alternate,Collections.emptyMap()));Map<Integer,String> to=new VoiceBank(output).labels(master.voiceEvents.getOrDefault(card,Collections.emptyMap()));int count=0;
                        for(Map.Entry<Integer,String> targetClip:to.entrySet())for(Map.Entry<Integer,String> donorClip:from.entrySet())if(targetClip.getValue().equals(donorClip.getValue())){output=new VoiceBank(output).replace(targetClip.getKey(),donorBank.clip(donorClip.getKey()));count++;break;}
                        if(count==0)throw new IOException("异画语音事件无法匹配，未写入任何更改");File audio=File.createTempFile("alternate-voice-",".pck",getCacheDir());java.nio.file.Files.write(audio.toPath(),output);batch.put(targetVoice.hash,audio);
                    }
                }
                if(follower)for(int i=0;i<3;i++)master.setField(card,i,coords[i]);
                runOnUiThread(()->{for(Map.Entry<String,File> entry:batch.entrySet()){
                    File old=staged.put(entry.getKey(),entry.getValue());if(old!=null)old.delete();
                }busy=false;recordFieldChange(card);Toast.makeText(this,"异画已加入待导出的 ZIP",Toast.LENGTH_SHORT).show();});
            }catch(Exception e){for(File file:batch.values())file.delete();runOnUiThread(()->{busy=false;updateControls();error(e);});}
        });
    }
    private ScrollView cardScroll;
    private boolean busy,dirty,exportAfterPick,originalExport,writeGame;
    private WebView home;
    private FrameLayout pages;
    private void disposePage(WebView view){
        if(view==null)return;
        if(view==libraryWeb)activeBridge=null;
        if(view.getParent() instanceof ViewGroup)((ViewGroup)view.getParent()).removeView(view);
        view.destroy();
    }
    private boolean inWorkspace;
    private String screen="home",settingsReturn="home";
    private int costFilter=-1,jobFilter=-1,rarityFilter=-1;
    private String packFilter="";
    private LinearLayout root,results,editor,content;
    private EditText query;
    private TextView status;
    private Button source,output,export;
    private final Set<Long> changed=new LinkedHashSet<>();
    private long[] catalog=new long[0];

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        diagnostics=new Diagnostics(this);diagnostics.record("INFO","app","启动安卓工坊",null);
        if(prefs().getString("output","").isEmpty())prefs().edit().putString("output","file:///storage/emulated/0/Download/影之工坊").apply();
        getWindow().setStatusBarColor(Color.WHITE);
        getWindow().setNavigationBarColor(Color.WHITE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizukuPermission);
        showHome();
        if(!prefs().getBoolean("hideGuide",false))guide();
        String saved=prefs().getString("source","");
        if(!saved.isEmpty()){prefs().edit().putBoolean("useShizuku",true).apply();rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(binderReady);}
    }
    @Override public void onConfigurationChanged(Configuration config){
        super.onConfigurationChanged(config);
        // Web pages adapt through media queries. Preserve the current editor and its drafts.
    }
    private void guide(){
        if(guideDialog!=null&&guideDialog.isShowing())return;
        android.app.Dialog dialog=new android.app.Dialog(this);
        guideDialog=dialog;dialog.setOnDismissListener(d->{guideDialog=null;});
        WebView page=new WebView(this);page.setBackgroundColor(Color.TRANSPARENT);page.getSettings().setJavaScriptEnabled(true);
        page.addJavascriptInterface(new Object(){
            @JavascriptInterface public void confirm(boolean hide){runOnUiThread(()->{prefs().edit().putBoolean("hideGuide",hide).apply();dialog.dismiss();});}
            @JavascriptInterface public void link(String id){runOnUiThread(()->openHelp(id));}
        },"Guide");
        dialog.setContentView(page);dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);dialog.show();
        dialog.getWindow().setLayout(Math.min(dp(820),getResources().getDisplayMetrics().widthPixels-dp(28)),(int)(getResources().getDisplayMetrics().heightPixels*.88));
        page.loadUrl("file:///android_asset/guide.html");
    }
    private void openHelp(String id){
        String url=id.equals("mt")?"https://mt.cc/download/":id.equals("download")?"https://shizuku.rikka.app/download/":"https://shizuku.rikka.app/guide/setup/";
        startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));
    }
    @Override protected void onDestroy(){
        stopAudio();if(guideDialog!=null)guideDialog.dismiss();disposePage(home);home=null;disposePage(libraryWeb);libraryWeb=null;
        rikka.shizuku.Shizuku.removeBinderReceivedListener(binderReady);rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizukuPermission);
        scanToken++;closeLookup();detachReader();worker.shutdown();super.onDestroy();
    }
    private void autoGame(){
        if(busy){Toast.makeText(this,"正在处理资源，请稍后再查找",Toast.LENGTH_LONG).show();return;}
        if(readerBinding){lookupMessage("正在连接 Shizuku 读取服务，请稍候…");return;}
        if(dirty){new AlertDialog.Builder(this).setTitle("存在未应用的修改").setMessage("请先应用或返回放弃草稿，再重新读取游戏目录。").setPositiveButton("确定",null).show();return;}
        if(!rikka.shizuku.Shizuku.pingBinder()){
            new AlertDialog.Builder(this).setTitle("需要 Shizuku 访问游戏目录").setMessage("支持官服及 B 服。请先进入对应游戏完成资源下载，再启动 Shizuku 并授权影之工坊，返回点击自动查找。").setPositiveButton("配置教程",(d,w)->openHelp("setup")).setNeutralButton("下载 Shizuku",(d,w)->openHelp("download")).setNegativeButton("取消",null).show();return;
        }
        lookupMessage("正在检查 Shizuku 授权…");pendingGamePath=null;
        afterShizuku=this::discoverGameDirectories;
        try{if(rikka.shizuku.Shizuku.checkSelfPermission()==android.content.pm.PackageManager.PERMISSION_GRANTED)bindGameReader();else {
            lookupMessage("请在 Shizuku 中授权影之工坊…");
            lookupUi.postDelayed(()->lookupFailed(new IOException("等待授权超时，请在 Shizuku 中授权后重新查找。")),45000);
            rikka.shizuku.Shizuku.requestPermission(410);
        }}catch(Exception e){lookupFailed(e);}
    }
    private void discoverGameDirectories(){
        if(busy){Toast.makeText(this,"正在处理资源，请稍后再查找",Toast.LENGTH_LONG).show();return;}
        busy=true;scanning=true;updateControls();
        final int token=++scanToken;
        final android.os.IBinder reader=gameReader;
        lookupMessage("正在查找官服和 B 服游戏目录…");
        lookupUi.postDelayed(()->{if(scanning&&scanToken==token)lookupFailed(new IOException("查找目录超时，请检查 Shizuku 和游戏资源后重新查找。"));},15000);
        new Thread(()->{
            android.os.Parcel data=android.os.Parcel.obtain(),reply=android.os.Parcel.obtain();
            try{
                data.writeInterfaceToken(GameReadService.TOKEN);
                if(reader==null||!reader.transact(5,data,reply,0))throw new IOException("Shizuku 服务需要重新连接，请重启工坊后重试");
                reply.readException();String[] found=reply.createStringArray();
                runOnUiThread(()->{
                    if(token!=scanToken)return;scanning=false;closeLookup();busy=false;updateControls();
                    if(found==null||found.length==0){error(new IOException("未找到官服或 B 服的完整游戏目录。请先进入游戏下载资源后重试。"));return;}
                    if(found.length==1){selectGameDirectory(found[0]);return;}
                    String[] labels=new String[found.length];for(int i=0;i<found.length;i++)labels[i]=GameDirectories.label(found[i])+"\n"+found[i];
                    new AlertDialog.Builder(this).setTitle("选择要编辑的游戏").setItems(labels,(d,n)->selectGameDirectory(found[n])).setNegativeButton("取消",null).show();
                });
            }catch(Exception e){runOnUiThread(()->{if(token==scanToken)lookupFailed(e);});}finally{data.recycle();reply.recycle();}
        },"atelier-directory-scan").start();
    }
    private void selectGameDirectory(String path){
        prefs().edit().putBoolean("useShizuku",true).apply();
        load(Uri.fromFile(new File(path)));
    }
    private String activeGameDirectory()throws IOException{
        if(sourceTree==null||!"file".equals(sourceTree.getScheme()))throw new IOException("请先通过 Shizuku 读取目标游戏目录");
        File root=new File(Objects.requireNonNull(sourceTree.getPath())).getCanonicalFile();
        if(!GameDirectories.supported(root))throw new IOException("当前目录不是受支持的官服或 B 服游戏目录");
        return root.getPath();
    }
    private void applyGameZip(Uri zip)throws IOException{
        if(gameReader==null||!gameReader.isBinderAlive())throw new IOException("请先启动 Shizuku 并在设置中自动查找游戏目录后再写入");
        android.os.Parcel data=android.os.Parcel.obtain(),reply=android.os.Parcel.obtain();
        try(android.os.ParcelFileDescriptor fd=getContentResolver().openFileDescriptor(zip,"r")){
            data.writeInterfaceToken(GameReadService.TOKEN);data.writeString(activeGameDirectory());Objects.requireNonNull(fd).writeToParcel(data,0);
            if(!gameReader.transact(4,data,reply,0))throw new IOException("写入服务版本过旧，请重新连接 Shizuku");reply.readException();reply.readInt();
        }catch(Exception e){throw new IOException("写入失败："+e.getMessage(),e);}finally{data.recycle();reply.recycle();}
    }
    private void settingsDialog(){if(!screen.equals("settings"))settingsReturn=screen;showWeb("settings.html","settings");}
    private LinearLayout page(String title){
        LinearLayout body=stack();body.setBackgroundColor(Color.WHITE);body.setPadding(dp(24),dp(16),dp(24),dp(16));
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(button("‹ 返回",this::showHome));
        TextView brand=text("影之工坊",18);brand.setTextColor(0xffb99a61);brand.setPadding(dp(16),0,0,0);header.addView(brand);body.addView(header);
        View line=new View(this);line.setBackgroundColor(0xffd4d9e4);LinearLayout.LayoutParams rule=new LinearLayout.LayoutParams(-1,dp(1));rule.setMargins(0,dp(16),0,dp(24));body.addView(line,rule);
        TextView heading=text(title,38);heading.setTypeface(null,android.graphics.Typeface.BOLD);body.addView(heading);
        ScrollView scroll=new ScrollView(this);LinearLayout area=stack();scroll.addView(area);body.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(body);return area;
    }
    private void backgroundPage(){showWeb("background.html","background");}
    private android.graphics.drawable.GradientDrawable outline(){
        android.graphics.drawable.GradientDrawable shape=new android.graphics.drawable.GradientDrawable();shape.setColor(Color.WHITE);shape.setCornerRadius(dp(7));shape.setStroke(dp(1),0xffc6cedd);return shape;
    }
    private void thumbnail(Asset asset,android.widget.ImageView view){
        worker.execute(()->{try{File draft=staged.get(asset.hash);
        File cached=new File(getCacheDir(),"thumb-"+channelCacheTag()+asset.hash+"-"+(draft==null?0:draft.lastModified())+".png");
        if(cached.isFile()){android.graphics.Bitmap ready=android.graphics.BitmapFactory.decodeFile(cached.getPath());if(ready!=null){runOnUiThread(()->{if(view.isAttachedToWindow())view.setImageBitmap(ready);else ready.recycle();});return;}}
        android.graphics.Bitmap bitmap=texture(asset,assetKey()).bitmap();android.graphics.Bitmap small=android.graphics.Bitmap.createScaledBitmap(bitmap,360,Math.max(1,Math.round(360f*bitmap.getHeight()/bitmap.getWidth())),true);if(bitmap!=small)bitmap.recycle();try(OutputStream out=new FileOutputStream(cached)){small.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);}runOnUiThread(()->{if(view.isAttachedToWindow())view.setImageBitmap(small);else small.recycle();});}catch(Exception|UnsatisfiedLinkError e){runOnUiThread(()->view.setContentDescription("预览暂不可用"));}});
    }
    private void chooseSource(){
        if(busy)return;
        if(dirty)new AlertDialog.Builder(this).setMessage("更换目录会放弃尚未导出的修改。").setNegativeButton("取消",null).setPositiveButton("继续",(d,w)->pick(GAME)).show();
        else pick(GAME);
    }
    private boolean split(){return getResources().getConfiguration().screenWidthDp>=700;}
    private void showHome(){
        inWorkspace=false;screen="home";
        disposePage(libraryWeb);libraryWeb=null;
        if(home!=null){
            home.setVisibility(View.VISIBLE);
            home.onResume();
            home.requestFocus();
            return;
        }
        pages=new FrameLayout(this);
        pages.setBackgroundColor(0xfff4f6fb);
        setContentView(pages);
        home=new WebView(this);
        home.getSettings().setJavaScriptEnabled(true);
        home.getSettings().setAllowFileAccessFromFileURLs(true);
        home.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){
                if(request.getUrl().toString().equals("https://atelier.invalid/settings")){view.post(MainActivity.this::settingsDialog);return true;}
                String route=request.getUrl().getLastPathSegment();
                if("cards".equals(route)||"workspace".equals(route))view.post(()->{inWorkspace=true;selected=0;render();});
                if("background".equals(route))view.post(MainActivity.this::backgroundPage);
                if("homes".equals(route))view.post(MainActivity.this::homesPage);
                return true;
            }
        });
        pages.addView(home);
        home.loadUrl("file:///android_asset/home.html");
    }
    @Override public void onBackPressed(){
        if(busy){Toast.makeText(this,"操作正在进行，请等待完成",Toast.LENGTH_SHORT).show();return;}
        if(libraryWeb!=null&&inWorkspace){
            libraryWeb.evaluateJavascript("(function(){const modal=document.querySelector('dialog[open]');if(modal){modal.close();return true}if(typeof handlePageBack==='function'&&handlePageBack())return true;const drawer=document.querySelector('.filters.open');if(drawer){toggle(false);return true}return false})()",value->{if(!"true".equals(value))backOneLevel();});
        }else backOneLevel();
    }
    private void backOneLevel(){
        if(screen.equals("cards")&&selected!=0){
            if(dirty){new AlertDialog.Builder(this).setTitle("放弃未写入的更改？").setMessage("返回将丢弃尚未写入游戏的卡牌草稿。").setPositiveButton("放弃并返回",(d,w)->discardCardDraft()).setNegativeButton("继续编辑",null).show();return;}
            selected=0;render();}
        else if(screen.equals("settings")&&settingsReturn.equals("cards"))render();
        else if(screen.equals("settings")&&settingsReturn.equals("background"))backgroundPage();
        else if(screen.equals("settings")&&settingsReturn.equals("homes"))homesPage();
        else if(inWorkspace)showHome();
        else super.onBackPressed();
    }
    private void discardCardDraft(){
        busy=true;worker.execute(()->{try{MasterTable disk=new MasterTable(readAsset(byHash(resourceHash)));runOnUiThread(()->{master=disk;for(File f:staged.values())f.delete();staged.clear();changed.clear();dirty=false;selected=0;busy=false;indexStyleAlternates();render();});}catch(Exception e){runOnUiThread(()->{busy=false;error(e);});}});
    }
    private android.content.SharedPreferences prefs(){return getSharedPreferences("atelier",MODE_PRIVATE);}
    private int dp(float n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}
    private TextView text(String label,int size){
        TextView view=new TextView(this);view.setText(label);view.setTextSize(size);view.setTextColor(0xff101622);
        return view;
    }
    private Button button(String label,Runnable action){
        Button button=new Button(this);button.setText(label);button.setAllCaps(false);button.setTextColor(0xff101622);button.setTextSize(15);button.setMinHeight(dp(48));button.setBackground(outline());button.setPadding(dp(16),dp(10),dp(16),dp(10));button.setOnClickListener(v->action.run());
        return button;
    }
    private LinearLayout stack(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private void renameDialog(){
        if(master==null||selected==0||busy)return;
        EditText name=new EditText(this);name.setText(master.name(selected));
        new AlertDialog.Builder(this).setTitle("自定义卡名").setView(name).setNegativeButton("取消",null)
            .setPositiveButton("保存",(d,w)->{try{String next=name.getText().toString().trim();if(next.isEmpty()||next.length()>60)throw new IOException("卡名须为 1–60 个字符");master.rename(selected,next);recordFieldChange(selected);}catch(Exception e){error(e);}})
            .setNeutralButton("恢复默认卡名",(d,w)->{try{master.rename(selected,master.originalLabels.get(master.cardKeys.get(selected)));recordFieldChange(selected);}catch(Exception e){error(e);}}).show();
    }
    private OutputStream encryptedOutput(File file,long seed)throws IOException{
        byte[] key=assetKey();return new FilterOutputStream(new FileOutputStream(file)){long position;
            public void write(int b)throws IOException{if(position>=256)b^=(key[(int)((position/8)%key.length)]^(byte)(seed>>>(8*(position%8))))&255;position++;out.write(b);}
            public void write(byte[] bytes,int offset,int length)throws IOException{byte[] buffer=new byte[Math.min(65536,length)];while(length>0){int n=Math.min(length,buffer.length);System.arraycopy(bytes,offset,buffer,0,n);for(int i=0;i<n;i++,position++)if(position>=256)buffer[i]^=key[(int)((position/8)%key.length)]^(byte)(seed>>>(8*(position%8)));out.write(buffer,0,n);offset+=n;length-=n;}}
        };
    }
    private File stageImageFile(int stage){return new File(channelFiles(),"stage-"+stage+".png");}
    private float landscapeScreenAspect(){
        int width,height;
        if(android.os.Build.VERSION.SDK_INT>=30){android.graphics.Rect bounds=getWindowManager().getMaximumWindowMetrics().getBounds();width=bounds.width();height=bounds.height();}
        else{android.util.DisplayMetrics display=new android.util.DisplayMetrics();getWindowManager().getDefaultDisplay().getRealMetrics(display);width=display.widthPixels;height=display.heightPixels;}
        if(width<=0||height<=0)throw new IllegalStateException("无法获取屏幕尺寸");
        return (float)Math.max(width,height)/Math.min(width,height);
    }
    private void cropStage(Uri uri){
        if(busy)return;busy=true;
        worker.execute(()->{try{
            android.graphics.BitmapFactory.Options bounds=new android.graphics.BitmapFactory.Options();bounds.inJustDecodeBounds=true;
            try(InputStream in=getContentResolver().openInputStream(uri)){android.graphics.BitmapFactory.decodeStream(in,null,bounds);}
            if(bounds.outWidth<=0||bounds.outHeight<=0)throw new IOException("无法读取图片");
            android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();options.inSampleSize=1;
            while((long)(bounds.outWidth/options.inSampleSize)*(bounds.outHeight/options.inSampleSize)>8*1024*1024)options.inSampleSize*=2;
            android.graphics.Bitmap bitmap;try(InputStream in=getContentResolver().openInputStream(uri)){bitmap=android.graphics.BitmapFactory.decodeStream(in,null,options);}
            if(bitmap==null)throw new IOException("图片解码失败");
            runOnUiThread(()->{
                busy=false;float screenAspect=landscapeScreenAspect();ArtCropView crop=new ArtCropView(this,bitmap,null,screenAspect,(float)bitmap.getWidth()/bitmap.getHeight());crop.cropGuides();
                LinearLayout panel=stack();panel.addView(text(String.format(Locale.ROOT,"已适配横屏比例 %.2f:1 · 边框内为保存区域\n拖动调整构图，滑动缩放；边框外不会保存",screenAspect),16));panel.addView(crop,new LinearLayout.LayoutParams(-1,dp(330)));
                SeekBar zoom=new SeekBar(this);zoom.setMax(300);zoom.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}public void onProgressChanged(SeekBar b,int p,boolean u){crop.setZoom(1+p/100f);}});panel.addView(zoom);
                AlertDialog dialog=new AlertDialog.Builder(this).setTitle("背景取景").setView(panel).setNegativeButton("取消",null).setPositiveButton("保存取景",(d,w)->{
                    android.graphics.Bitmap result=crop.result(2048,Math.max(1,Math.round(2048/screenAspect)));
                    try(FileOutputStream out=new FileOutputStream(stageImageFile(selectedStage))){result.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);if(libraryWeb!=null)libraryWeb.evaluateJavascript("stageImageReady()",null);}catch(Exception e){error(e);}finally{result.recycle();}
                }).create();dialog.setOnDismissListener(d->bitmap.recycle());dialog.show();
            });
        }catch(Exception e){runOnUiThread(()->{busy=false;error(e);});}});
    }
    private StageResources.Ref skyShader()throws Exception{
        Asset shader=assets.get("shader");if(shader==null)throw new IOException("资源索引缺少着色器");
        if(cachedSkyShader!=null&&shader.hash.equals(cachedSkyHash))return cachedSkyShader;
        try(InputStream in=resourceInput(sourceTree,"dat/"+shader.hash.substring(0,2)+"/"+shader.hash);DiskBundle bundle=new DiskBundle(in,assetKey(),shader.seed,getCacheDir())){cachedSkyShader=StageResources.skyShader(bundle);cachedSkyHash=shader.hash;return cachedSkyShader;}
    }
    private void stageWrite(int stage,boolean compatibility,int size,float exposure,boolean neutral,boolean restore){
        stageWrite(stage,compatibility,size,exposure,neutral,restore,0);
    }
    private void stageWrite(int stage,boolean compatibility,int size,float exposure,boolean neutral,boolean restore,double white){
        if(!Double.isFinite(white)||white<0||white>100){error(new IOException("白化程度须在 0 到 100 之间"));return;}
        diagnostics.record("INFO","background","写入请求 stage="+stage+"; compatibility="+compatibility+"; size="+size+"; exposure="+exposure+"; neutral="+neutral+"; white="+white+"; restore="+restore,null);
        if(busy)return;
        if(master==null||gameReader==null){error(new IOException("请先通过 Shizuku 读取游戏"));return;}
        if(dirty){error(new IOException("请先写入或还原卡牌草稿"));return;}
        busy=true;worker.execute(()->{
            Map<String,File> changes=new LinkedHashMap<>();File payload=null;android.graphics.Bitmap image=null;
            try{
                CardBackups backups=cardBackups();List<Asset> scenes=new ArrayList<>();String pattern=String.format(Locale.ROOT,"Scenes/BGb%05d",stage);
                for(Asset a:assets.values())if(a.path.equals(pattern+"_Reduction")||a.path.equals(pattern+"_FullBake_Reduction"))scenes.add(a);
                if(scenes.isEmpty())throw new IOException("没有找到此场地的对局资源");
                byte[] faces=null;
                if(!restore){
                    File source=stageImageFile(stage);if(!source.isFile())throw new IOException("请先导入背景图片并调整取景");
                    if(size==2048&&compatibility&&Runtime.getRuntime().maxMemory()<512L*1024*1024)throw new IOException("当前设备应用内存不足以生成 2048 非压缩六面纹理，请选择 1024");
                    image=android.graphics.BitmapFactory.decodeFile(source.getPath());if(image==null)throw new IOException("背景图片损坏");
                    float[] basis;
                    if(stage==101)basis=new float[]{1,0,0,0,0,-1,0,1,0};
                    else{String camera=String.format(Locale.ROOT,"Work/FieldTest/BattleViewCameraSetting/BattleView_BGb%05d",stage);byte[] raw=originalResource(camera);TextureBundle.crypt(raw,assetKey(),assets.get(camera).seed);basis=new StageResources(raw).cameraBasis(stage);}
                    int[] argb=new int[image.getWidth()*image.getHeight()];image.getPixels(argb,0,image.getWidth(),0,0,image.getWidth(),image.getHeight());
                    BackgroundImage.whiten(argb,white);
                    System.loadLibrary("atelier_voice");faces=StageResources.generateFaces(argb,image.getWidth(),image.getHeight(),basis,size,compatibility);if(faces==null)throw new IOException("背景六面纹理生成失败");
                    image.recycle();image=null;
                }
                StageResources.Ref shader=restore?null:skyShader();
                for(Asset scene:scenes){
                    File file=File.createTempFile("stage-write-",".dat",getCacheDir());changes.put(scene.path,file);
                    if(restore){if(!backups.contains(scene.hash))throw new IOException("此场地没有当前版本的原始备份");java.nio.file.Files.write(file.toPath(),backups.read(scene.hash));}
                    else{byte[] raw=originalResource(scene.path);TextureBundle.crypt(raw,assetKey(),scene.seed);try(OutputStream out=encryptedOutput(file,scene.seed)){new StageResources(raw).rebuildTo(shader,faces,size,compatibility,stage,exposure,neutral,out);}}
                }
                Set<String> hashes=new LinkedHashSet<>();for(String name:changes.keySet()){Asset asset=assets.get(name);if(!backups.contains(asset.hash))backups.capture(asset.hash,readAsset(asset));hashes.add(asset.hash);}backups.record(Collections.singletonMap(-1000000000L-stage,hashes));
                String directory=prefs().getString("backup",prefs().getString("output",""));if(directory.isEmpty())directory=Uri.fromFile(new File("/storage/emulated/0/Download/影之工坊")).toString();
                Uri backup=createZip(Uri.parse(directory),"影之工坊-背景备份-"+stage+"-"+System.currentTimeMillis()+".zip");
                try(ZipOutputStream zip=new ZipOutputStream(exportOutput(backup))){for(String h:hashes)zipEntry(zip,"dat/"+h.substring(0,2)+"/"+h,backups.read(h));}
                payload=File.createTempFile("stage-commit-",".zip",getCacheDir());
                try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(payload))){for(Map.Entry<String,File> e:changes.entrySet()){Asset asset=assets.get(e.getKey());zip.putNextEntry(new ZipEntry("dat/"+asset.hash.substring(0,2)+"/"+asset.hash));try(InputStream in=new FileInputStream(e.getValue())){copy(in,zip);}zip.closeEntry();}}
                applyGameZip(Uri.fromFile(payload));
                editJournal().stage(stage,compatibility,size,exposure,neutral,restore,white);
                if(restore)stageImageFile(stage).delete();
                AppliedResources applied=new AppliedResources(channelFiles());for(Map.Entry<String,File> e:changes.entrySet()){if(restore)applied.remove(e.getKey());else recordApplied(applied,e.getKey(),assets.get(e.getKey()).seed,-1000000000L-stage,new FileInputStream(e.getValue()));}
                runOnUiThread(()->{busy=false;if(libraryWeb!=null)libraryWeb.evaluateJavascript("stageFinished(true,"+JSONObject.quote(restore?"已恢复背景，重启游戏查看。":"已备份并替换背景，重启游戏查看。")+")",null);});
            }catch(Exception|OutOfMemoryError e){diagnostics.record("ERROR","background",e.getMessage(),e);runOnUiThread(()->{busy=false;if(libraryWeb!=null)libraryWeb.evaluateJavascript("stageFinished(false,"+JSONObject.quote(e instanceof OutOfMemoryError?"应用内存不足，请选择 1024 兼容分辨率后重试。":String.valueOf(e.getMessage()))+")",null);});}
            finally{if(image!=null)image.recycle();if(payload!=null)payload.delete();for(File f:changes.values())f.delete();}
        });
    }

    private String homeName(long id){return master==null?"主界面 "+id:master.homeNames.getOrDefault(id,"主界面 "+id);}
    private byte[] originalResource(String name)throws Exception{
        Asset asset=assets.get(name);if(asset==null)throw new IOException("当前版本缺少资源："+name);
        CardBackups backups=cardBackups();return backups.contains(asset.hash)?backups.read(asset.hash):readAsset(asset);
    }
    private HomeResources.Source homeSource(){return new HomeResources.Source(){
        public byte[] original(String name)throws Exception{return originalResource(name);}
        public List<String> dependencies(String name){return resourceDependencies.getOrDefault(name,Collections.emptyList());}
        public long seed(String name)throws Exception{Asset asset=assets.get(name);if(asset==null)throw new IOException("缺少资源："+name);return asset.seed;}
        public byte[] key()throws Exception{return assetKey();}
    };}
    private void homesPage(){selectedHome=0;showWeb("homes.html","homes");}
    private void homeResult(boolean ok,String message){
        if(diagnostics!=null)diagnostics.record(ok?"INFO":"ERROR","home",message,null);
        if(libraryWeb!=null&&screen.equals("homes"))libraryWeb.evaluateJavascript("homeFinished("+ok+","+JSONObject.quote(message)+")",null);
        else Toast.makeText(this,message,Toast.LENGTH_LONG).show();
    }
    private int prepareHomeAudio(Map<String,byte[]> changes,long targetId,long donorId,boolean restore,CardBackups backups)throws Exception{
                int audioCount=0;
                for(Asset targetVoice:assets.values())if(targetVoice.path.startsWith("sound/Android/d/")&&targetVoice.path.endsWith("/dx_home_"+targetId+".pck")){
                    if(restore){if(backups.contains(targetVoice.hash))changes.put(targetVoice.path,backups.read(targetVoice.hash));continue;}
                    String sourceName=targetVoice.path.replace("/dx_home_"+targetId+".pck","/dx_home_"+donorId+".pck");
                    if(!assets.containsKey(sourceName)){if(backups.contains(targetVoice.hash))changes.put(targetVoice.path,backups.read(targetVoice.hash));continue;}
                    VoiceBank source=new VoiceBank(originalResource(sourceName));byte[] output=originalResource(targetVoice.path);int bankMapped=0;
                    for(int n=1;n<=32;n++){
                        Map<Integer,String> from=source.labels(Collections.singletonMap("Play_dx_home_"+donorId+"_"+n,"line"));
                        VoiceBank destination=new VoiceBank(output);Map<Integer,String> to=destination.labels(Collections.singletonMap("Play_dx_home_"+targetId+"_"+n,"line"));
                        if(from.size()==1&&to.size()==1){output=destination.replace(to.keySet().iterator().next(),source.clip(from.keySet().iterator().next()));audioCount++;bankMapped++;}
                    }
                    if(bankMapped==0)throw new IOException("主界面语音事件格式不兼容，已取消写入："+targetVoice.path);
                    changes.put(targetVoice.path,output);
                }
        return audioCount;
    }
    private void replaceHome(long targetId,long donorId,boolean restore){
        diagnostics.record("INFO","home","写入请求 target="+targetId+"; source="+donorId+"; restore="+restore,null);
        if(busy)return;
        if(master==null){homeResult(false,"请先在设置中通过 Shizuku 读取游戏目录");return;}
        if(gameReader==null||!gameReader.isBinderAlive()){homeResult(false,"请先启动 Shizuku，并在设置中连接游戏目录");return;}
        if(dirty){homeResult(false,"存在未写入的卡牌草稿，请先写入或还原草稿后再替换主界面");return;}
        busy=true;worker.execute(()->{
            File payload=null;Uri backupZip=null;
            try{
                CardBackups backups=cardBackups();Asset target=assets.get(HomeResources.name(targetId));if(target==null)throw new IOException("此版本缺少目标主界面");
                Map<String,byte[]> changes=new LinkedHashMap<>();
                if(restore){if(!backups.contains(target.hash))throw new IOException("此主界面尚无原始备份");changes.put(target.path,backups.read(target.hash));}
                else changes.put(target.path,HomeResources.replacement(homeSource(),targetId,donorId));
                MasterTable currentMaster=new MasterTable(readAsset(assets.get("Master/mastermemory.bytes")));
                MasterTable defaults=new MasterTable(backups.contains(resourceHash)?backups.read(resourceHash):currentMaster.bytes);
                currentMaster.setHomeMessages(targetId,defaults.homeMessages(restore?targetId:donorId));
                if(currentMaster.labelsEdited())changes.put("Master/mastermemory.bytes",currentMaster.encode());
                int audioCount=prepareHomeAudio(changes,targetId,donorId,restore,backups);
                Set<String> hashes=new LinkedHashSet<>();
                for(String name:changes.keySet()){Asset asset=assets.get(name);if(!backups.contains(asset.hash))backups.capture(asset.hash,readAsset(asset));hashes.add(asset.hash);}
                backups.record(Collections.singletonMap(-targetId,hashes));
                String setting=prefs().getString("backup",prefs().getString("output",""));
                if(setting.isEmpty())setting=Uri.fromFile(new File("/storage/emulated/0/Download/影之工坊")).toString();
                backupZip=createZip(Uri.parse(setting),"影之工坊-主界面备份-"+targetId+"-"+System.currentTimeMillis()+".zip");
                try(ZipOutputStream zip=new ZipOutputStream(exportOutput(backupZip))){for(String hash:hashes)zipEntry(zip,"dat/"+hash.substring(0,2)+"/"+hash,backups.read(hash));}
                payload=File.createTempFile("home-write-",".zip",getCacheDir());
                try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(payload))){for(Map.Entry<String,byte[]> entry:changes.entrySet()){Asset asset=assets.get(entry.getKey());zipEntry(zip,"dat/"+asset.hash.substring(0,2)+"/"+asset.hash,entry.getValue());}}
                applyGameZip(Uri.fromFile(payload));
                editJournal().home(targetId,donorId,restore);
                AppliedResources applied=new AppliedResources(channelFiles());for(Map.Entry<String,byte[]> e:changes.entrySet())if(!e.getKey().equals("Master/mastermemory.bytes")){if(restore)applied.remove(e.getKey());else recordApplied(applied,e.getKey(),assets.get(e.getKey()).seed,-targetId,new ByteArrayInputStream(e.getValue()));}
                final MasterTable updated=new MasterTable(currentMaster.encode());final int voices=audioCount;
                runOnUiThread(()->{master=updated;busy=false;homeResult(true,(restore?"已恢复原主界面":"已替换主界面，已映射 "+voices+" 条点击语音")+"。备份已保存，重启游戏查看。");});
            }catch(OutOfMemoryError e){diagnostics.record("ERROR","memory","生成主界面时 Java 堆内存不足",e);runOnUiThread(()->{busy=false;homeResult(false,"生成主界面时应用内存不足，请重启工坊后重试，并导出日志反馈。");});
            }catch(Exception e){diagnostics.record("ERROR","home",e.getMessage(),e);runOnUiThread(()->{busy=false;homeResult(false,e.getMessage()==null?e.toString():e.getMessage());});}
            finally{if(payload!=null)payload.delete();}
        });
    }

    private String libraryState="";
    private WebView libraryWeb;
    private LibraryBridge activeBridge;
    private final class LibraryBridge {
        volatile VoiceBank voiceSource;
        @JavascriptInterface public void volume(int index,int percent){runOnUiThread(()->{
            if(activeBridge!=this||libraryWeb==null)return;
            if(busy||voiceSource==null||master==null||selected==0||voiceAsset(selected)==null){
                libraryWeb.evaluateJavascript("voiceFailed("+index+")",null);return;
            }
            voiceAsset=voiceAsset(selected);voiceIndex=index;stageVoice(null,percent);
        });}
        synchronized WebResourceResponse previewVoice(int index)throws Exception{
            File ogg=File.createTempFile("wave-",".ogg",getCacheDir());
            try{
                AudioEncoder.unpack(MainActivity.this,voiceSource.clip(index),ogg);
                WebResourceResponse response=new WebResourceResponse("audio/ogg",null,new FileInputStream(ogg));
                Map<String,String> headers=new HashMap<>();
                headers.put("Access-Control-Allow-Origin","*");headers.put("Cache-Control","no-store");
                response.setResponseHeaders(headers);return response;
            }finally{ogg.delete();} // Android keeps the open stream readable until WebView closes it.
        }
        @JavascriptInterface public String homes(){
            org.json.JSONArray list=new org.json.JSONArray();
            if(master!=null)for(Map.Entry<Long,String> entry:master.homeNames.entrySet())if(assets.containsKey(HomeResources.name(entry.getKey()))){
                try{list.put(new JSONObject().put("id",entry.getKey()).put("name",entry.getValue()).put("cover","UI/Home/utx_pict_Illustration_"+entry.getKey()).put("preview","UI/ArtCollection/Textures/BG/bg_artcollection_home_illustration_"+entry.getKey()));}catch(Exception ignored){}
            }
            return list.toString();
        }
        @JavascriptInterface public String homeCurrent(String value){
            try{long id=Long.parseLong(value);Asset asset=assets.get(HomeResources.name(id));return Long.toString(HomeResources.sourceId(readAsset(asset),assetKey(),asset.seed,id));}catch(Exception e){return value;}
        }
        @JavascriptInterface public void homeWrite(String target,String donor,boolean restore){runOnUiThread(()->{try{replaceHome(Long.parseLong(target),Long.parseLong(donor),restore);}catch(Exception e){homeResult(false,e.getMessage());}});}

        @JavascriptInterface public String catalog(){
            JSONObject out=new JSONObject();org.json.JSONArray list=new org.json.JSONArray();
            try{
                out.put("connected",master!=null);
                if(master!=null)for(long id:catalog){
                    int type=master.types.getOrDefault(id,0);String art=master.artwork.get(id);String evo=evolvedArt(id);org.json.JSONArray packs=new org.json.JSONArray();Set<String> uniquePacks=new LinkedHashSet<>();for(long related:master.catalogGroups.getOrDefault(id,Collections.singletonList(id)))uniquePacks.add(master.packs.getOrDefault(related,"附属卡牌"));for(String pack:uniquePacks)packs.put(pack);
                    String image="Assets/_Wizard2Resources/Card/Textures/"+art;if(!assets.containsKey(image))image="Card/Header/log_"+art;
                    list.put(new JSONObject().put("id",Long.toString(id)).put("name",master.name(id))
                        .put("cost",master.costs.getOrDefault(id,0)).put("job",master.jobs.getOrDefault(id,0))
                        .put("rarity",master.rarities.getOrDefault(id,1)).put("pack",master.packs.getOrDefault(id,"附属卡牌"))
                        .put("packs",packs).put("evoImage",type==1&&evo!=null?"Assets/_Wizard2Resources/Card/Textures/"+evo:"").put("type",type==1?1:type==4?2:3).put("alternate",alternates.containsKey(art)).put("modified",changed.contains(id)||appliedOwners.contains(id)).put("image",image));
                }
                out.put("cards",list);
            }catch(Exception e){android.util.Log.e("Atelier","catalog",e);}
            return out.toString();
        }
        @JavascriptInterface public String details(){
            JSONObject data=new JSONObject();org.json.JSONArray slots=new org.json.JSONArray();
            try{
                data.put("id",Long.toString(selected)).put("name",master==null?"":master.name(selected)).put("connected",master!=null)
                    .put("gamePath",prefs().getString("source","尚未选择")).put("output",prefs().getString("output","尚未选择")).put("backup",prefs().getString("backup","与导出目录相同（可更改）"));
                if(master!=null&&selected!=0){
                    String base=master.artwork.get(selected),evo=evolvedArt(selected);
                    if(master.types.getOrDefault(selected,0)==1&&evo==null&&base!=null&&base.endsWith("00")&&assets.containsKey("Card/Header/log_"+base.substring(0,base.length()-2)+"01"))evo=base.substring(0,base.length()-2)+"01";
                    data.put("description",master.descriptions.getOrDefault(selected,"")).put("follower",master.types.getOrDefault(selected,0)==1)
                        .put("alternate",alternates.containsKey(base)).put("voice",voiceAsset(selected)!=null);
                    boolean follower=master.types.getOrDefault(selected,0)==1;
                    Set<String> numbers=new LinkedHashSet<>();Map<String,String> titles=new HashMap<>();Map<String,Integer> states=new HashMap<>();
                    numbers.add(base);titles.put(base,follower?"进化前":"原始卡牌");states.put(base,0);
                    if(follower&&evo!=null&&!evo.equals(base)){numbers.add(evo);titles.put(evo,"进化后");states.put(evo,1);}
                    int group=0;for(String art:alternates.getOrDefault(base,new TreeSet<>())){
                        if(numbers.contains(art))continue;group++;numbers.add(art);titles.put(art,"异画"+group+(follower?"（进化前）":""));states.put(art,0);
                        String after=Long.toString(Long.parseLong(art)+1);if(follower&&assets.containsKey("Card/Header/log_"+after)&&(assets.containsKey("Assets/_Wizard2Resources/Card/Textures/"+after)||assets.containsKey("Card/Materials/"+after+"_M")||assets.containsKey("Assets/_Wizard2Resources/Card/Textures/"+after+"_front"))){numbers.add(after);titles.put(after,"异画"+group+"（进化后）");states.put(after,1);}
                    }
                    for(String number:numbers){
                        int imageState=states.getOrDefault(number,0);String title=titles.get(number);
                        String[] paths={"Assets/_Wizard2Resources/Card/Textures/"+number,"Card/Header/log_"+number,"Card/IconCrest/CRT_"+number,"UI/Emblem/utx_tex_em_"+number};
                        if(!assets.containsKey(paths[0])&&assets.containsKey("Card/Materials/"+number+"_M"))paths[0]="Card/Materials/"+number+"_M";
                        String[] labels={"卡面","横幅 / 记牌器小图","纹章","信仰"};
                        boolean layered=assets.containsKey(paths[0]+"_back")&&assets.containsKey(paths[0]+"_front");
                        if(layered)for(String role:new String[]{"back","front"})slots.put(new JSONObject().put("path",paths[0]+"_"+role).put("label",title+" · "+(role.equals("back")?"后景图层":"前景图层")).put("kind",0).put("art",number).put("state",imageState).put("layer",role));
                        for(int i=0;i<2;i++)if((i!=0||!layered)&&assets.containsKey(paths[i]))slots.put(new JSONObject().put("path",paths[i]).put("label",title+" · "+labels[i]).put("kind",i).put("art",number).put("state",imageState).put("foil",i==0&&assets.containsKey(premiumMaterial(number))));
                    }
                }
                if(master!=null&&selected!=0)for(long linked:master.links.getOrDefault(selected,Collections.emptySet())){
                    String art=master.artwork.get(linked);if(art==null||linked==selected)continue;
                    String path="Card/IconCrest/CRT_"+art;
                    if(assets.containsKey(path))slots.put(new JSONObject().put("path",path).put("label",(assets.containsKey("UI/Emblem/utx_tex_em_"+art)?"信仰":"纹章")+" "+master.name(linked)).put("kind",2).put("art",art));
                }
                data.put("rarity",master==null?1:master.rarities.getOrDefault(selected,1));data.put("slots",slots);
            }catch(Exception e){android.util.Log.e("Atelier","details",e);}
            return data.toString();
        }
        @JavascriptInterface public String fields(String art){
            JSONObject data=new JSONObject();
            try{
                String before=beforeArt(art);
                boolean base=before.equals(master.artwork.get(selected));
                org.json.JSONArray current=new org.json.JSONArray(),original=new org.json.JSONArray();
                for(int state=0;state<3;state++){
                    for(float value:base?master.field(selected,state,false):master.resourceField(master.resourceForArt.getOrDefault(before,Long.parseLong(before)),state,false))current.put(value);
                    for(float value:base?master.field(selected,state,true):master.resourceField(master.resourceForArt.getOrDefault(before,Long.parseLong(before)),state,true))original.put(value);
                }
                data.put("current",current).put("original",original);
            }catch(Exception e){try{data.put("error",e.getMessage());}catch(Exception ignored){}}
            return data.toString();
        }
        @JavascriptInterface public void saveFields(String art,String json){
            long owner=selected;
            runOnUiThread(()->{try{
                if(master==null||owner!=selected)return;
                org.json.JSONArray values=new org.json.JSONArray(json);if(values.length()!=12)throw new IOException("取景参数无效");
                String before=beforeArt(art);
                MasterTable next=master.copyForEdit();
                for(int state=0;state<3;state++){
                    float[] row=new float[4];for(int i=0;i<4;i++)row[i]=(float)values.getDouble(state*4+i);
                    if(before.equals(master.artwork.get(owner)))next.setField(owner,state,row);else next.setResourceField(master.resourceForArt.getOrDefault(before,Long.parseLong(before)),state,row);
                }
                master=next;recordFieldChange(owner);Toast.makeText(MainActivity.this,"取景已加入待导出的修改",Toast.LENGTH_SHORT).show();
            }catch(Exception e){error(e);}});
        }
        @JavascriptInterface public void chooseImage(String path){runOnUiThread(()->{if(!busy&&assets.containsKey(path)){pickingAsset=assets.get(path);selectFile("image/*",IMAGE);}});}
        @JavascriptInterface public String voices(){
            org.json.JSONArray list=new org.json.JSONArray();
            try{
                long card=selected;
                MasterTable table=master;
                Asset asset=voiceAsset(card);if(asset==null)return "[]";
                VoiceBank bank=new VoiceBank(current(asset));
                voiceSource=bank;
                Map<Integer,String> labels=bank.labels(VoiceTitles.events(table,card));
                List<Integer> order=new ArrayList<>();
                for(int i=0;i<bank.clips.size();i++)order.add(i);
                order.sort(Comparator.comparingInt(i->VoiceTitles.rank(labels.getOrDefault(i,"其他语音"))));
                for(int i:order){
                    String label=labels.getOrDefault(i,"其他语音");
                    int rank=VoiceTitles.rank(label);
                    String group=rank==6?"技能语音":rank==7?"其他语音":"动作语音";
                    list.put(new JSONObject().put("index",i).put("id",Long.toString(bank.clips.get(i).id)).put("label",label).put("group",group));
                }
            }catch(Exception e){android.util.Log.e("Atelier","voices",e);}
            return list.toString();
        }
        @JavascriptInterface public void voice(int index,boolean replace){runOnUiThread(()->{
            if(busy||master==null)return;
            Asset asset=voiceAsset(selected);if(asset==null)return;
            if(replace){voiceAsset=asset;voiceIndex=index;selectFile("*/*",VOICE);}
            else{
                busy=true;worker.execute(()->{try{byte[] clip=new VoiceBank(current(asset)).clip(index);runOnUiThread(()->{busy=false;playClip(clip);});}
                catch(Exception e){runOnUiThread(()->{busy=false;error(e);});}});
            }
        });}
        @JavascriptInterface public String foilNative(String art,String mode){try{
            FoilPreview model=foilModel(art,mode);UnityTree.Value pointer=model.material.get("m_Shader");int fileId=(int)pointer.get("m_FileID").number();if(fileId<1)throw new IOException("材质未引用共享着色器");String cab=model.files.get(model.materialFile).externals.get(fileId-1);cab=cab.substring(cab.lastIndexOf('/')+1);long shaderId=pointer.get("m_PathID").number();Asset shader=assets.get("shader");if(shader==null)throw new IOException("当前游戏缺少着色器资源");Set<String> keywords=new HashSet<>();UnityTree.Value valid=model.material.optional("m_ValidKeywords");if(valid!=null)for(UnityTree.Value k:valid.array().children)keywords.add(k.text);
            File folder=new File(getCacheDir(),"native-foil");folder.mkdirs();UnityTree.Value tree;

            // Shader type metadata is needed with its body; cache only the selected final program.
            if(!keywords.contains("_UINORMAL_MODE_ON")&&!keywords.contains("_UINORMAL_MODE_OFF")){UnityTree.Value normal=model.floats.get("_UiNormal_Mode");keywords.add(normal!=null&&normal.decimal()!=0?"_UINORMAL_MODE_ON":"_UINORMAL_MODE_OFF");}
            List<String> sorted=new ArrayList<>(keywords);Collections.sort(sorted);File program=new File(folder,shader.hash+"-"+Long.toUnsignedString(shaderId)+"-"+Integer.toHexString(sorted.toString().hashCode())+".json");JSONObject result;
            if(program.isFile())result=new JSONObject(new String(java.nio.file.Files.readAllBytes(program.toPath()),"UTF-8"));else{
                byte[] key=assetKey();InputStream encrypted=resourceInput(sourceTree,"dat/"+shader.hash.substring(0,2)+"/"+shader.hash);InputStream decoded=new FilterInputStream(encrypted){long offset;public int read(byte[] b,int off,int len)throws IOException{int n=in.read(b,off,len);for(int i=0;i<n;i++){long p=offset+i;if(p>=256)b[off+i]^=key[(int)((p/8)%key.length)]^(byte)(shader.seed>>>(8*(p%8)));}if(n>0)offset+=n;return n;}public int read()throws IOException{byte[] b=new byte[1];return read(b,0,1)<0?-1:b[0]&255;}public long skip(long n)throws IOException{byte[] b=new byte[8192];long count=0;while(count<n){int k=read(b,0,(int)Math.min(b.length,n-count));if(k<0)break;count+=k;}return count;}};
                tree=NativeFoil.extract(decoded,cab,shaderId,folder);result=NativeFoil.programs(tree,keywords);java.nio.file.Files.write(program.toPath(),result.toString().getBytes("UTF-8"));
            }
            JSONObject inputs=model.nativeInputs();result.put("values",inputs.getJSONObject("values")).put("textures",inputs.getJSONObject("textures"));return result.toString();
        }catch(Throwable e){diagnostics.record("ERROR","native-foil",e.getMessage(),e);return "{\"error\":"+JSONObject.quote(String.valueOf(e.getMessage()))+"}";}}
        @JavascriptInterface public String foilPreview(String art,String mode){try{return foilModel(art,mode).preview().toString();}catch(Exception e){diagnostics.record("ERROR","foil",e.getMessage(),e);return "{\"error\":"+JSONObject.quote(String.valueOf(e.getMessage()))+"}";}}
        @JavascriptInterface public void foilStage(String art,String mode){runOnUiThread(()->stageFoil(art,mode));}
        @JavascriptInterface public String stages(){
            org.json.JSONArray list=new org.json.JSONArray();
            try{List<String> paths=new ArrayList<>(assets.keySet());Collections.sort(paths);for(String path:paths)if(path.startsWith("Battle/Textures/FieldLow/Field"))list.put(new JSONObject().put("path",path).put("name","场地 "+path.substring(path.lastIndexOf("Field")+5)));}catch(Exception e){android.util.Log.e("Atelier","stages",e);}
            return list.toString();
        }
        @JavascriptInterface public void stageImage(String value){runOnUiThread(()->{try{selectedStage=Integer.parseInt(value);if(!busy)selectFile("image/*",STAGE_IMAGE);}catch(Exception e){error(e);}});}
        @JavascriptInterface public boolean stageHasImage(String value){try{return stageImageFile(Integer.parseInt(value)).isFile();}catch(Exception e){return false;}}
        @JavascriptInterface public String stageRecipe(String value){try{JSONObject stages=editJournal().read().optJSONObject("stages");JSONObject recipe=stages==null?null:stages.optJSONObject(Integer.toString(Integer.parseInt(value)));return recipe==null?"{}":recipe.toString();}catch(Exception e){diagnostics.record("WARN","background","读取背景设置失败",e);return "{}";}}
        @JavascriptInterface public void stageApply(String value,boolean compatibility,int size,double exposure,boolean neutral,boolean restore,double white){runOnUiThread(()->{try{if(!Double.isFinite(exposure)||exposure< -5||exposure>5)throw new IOException("曝光须在 -5 到 5 之间");stageWrite(Integer.parseInt(value),compatibility,size,(float)exposure,neutral,restore,white);}catch(Exception e){error(e);}});}
        @JavascriptInterface public void action(String value){runOnUiThread(()->{diagnostics.record("INFO","action",value+"; screen="+screen+"; card="+selected,null);
            if(value.equals("back")){selected=0;showLibrary();}
            else if(value.equals("game"))autoGame();
            else if(value.equals("write"))new AlertDialog.Builder(MainActivity.this).setTitle("备份并写入").setMessage("请先关闭游戏。将自动备份并写入全部待应用的卡牌修改，完成后重新启动游戏。").setNegativeButton("取消",null).setPositiveButton("确认写入",(d,w)->{writeGame=true;startExport(false);}).show();
            else if(value.equals("output"))pick(OUTPUT);
            else if(value.equals("backup"))pick(BACKUP);
            else if(value.equals("import"))new AlertDialog.Builder(MainActivity.this).setTitle("导入配置").setMessage("安卓配置将自动备份并写入当前游戏。请关闭游戏后继续；PC 图片配置将先导入草稿。") .setNegativeButton("取消",null).setPositiveButton("选择配置",(d,w)->pickNames()).show();
            else if(value.equals("guide"))guide();
            else if(value.equals("logs"))exportDiagnostics();
            else if(value.equals("recover"))recoverMaster();
            else if(value.equals("export"))exportConfiguration(0);
            else if(value.equals("restore"))restoreAllChanges();
            else if(master!=null&&selected!=0){
                if(value.equals("exportCard"))exportConfiguration(selected);
                else if(value.equals("restoreCard"))confirmRestoreCard();
                else if(value.equals("alternate"))pickAlternate(selected);
                else if(value.equals("voice")){Asset a=voiceAsset(selected);if(a!=null)selectVoice(a);}
                else if(value.startsWith("field:"))editField(selected,Integer.parseInt(value.substring(6)));
                else if(value.equals("rename"))renameDialog();
            }
        });}
        @JavascriptInterface public void image(String path){runOnUiThread(()->{Asset a=assets.get(path);if(a!=null)previewTexture(a,a.texture());});}
        @JavascriptInterface public String filterState(){return libraryState;}
        @JavascriptInterface public void saveFilters(String state){libraryState=state;}
        @JavascriptInterface public void openCard(String value){runOnUiThread(()->{try{long id=Long.parseLong(value);if(master!=null&&master.cardKeys.containsKey(id)){selected=id;render();}}catch(Exception e){error(e);}});}
        @JavascriptInterface public void back(){runOnUiThread(MainActivity.this::onBackPressed);}
        @JavascriptInterface public void home(){runOnUiThread(MainActivity.this::showHome);}
        @JavascriptInterface public void settings(){runOnUiThread(MainActivity.this::settingsDialog);}
    }
    private void showLibrary(){showWeb("library.html","cards");}
    private void showWeb(String filename,String pageScreen){
        if(home!=null&&home.getVisibility()==View.VISIBLE){home.onPause();home.setVisibility(View.INVISIBLE);}
        screen=pageScreen;inWorkspace=true;
        disposePage(libraryWeb);libraryWeb=null;
        libraryWeb=new WebView(this);libraryWeb.setBackgroundColor(Color.WHITE);libraryWeb.getSettings().setJavaScriptEnabled(true);
        LibraryBridge bridge=new LibraryBridge();
        activeBridge=bridge;
        libraryWeb.addJavascriptInterface(bridge,"Atelier");
        libraryWeb.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest req){return true;}
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest req){
                Uri uri=req.getUrl();
                if("https".equals(uri.getScheme())&&"atelier.invalid".equals(uri.getHost())&&uri.getPath().startsWith("/voice/")){
                    try{return bridge.previewVoice(Integer.parseInt(uri.getLastPathSegment()));}
                    catch(Exception|UnsatisfiedLinkError e){return new WebResourceResponse("audio/ogg",null,new ByteArrayInputStream(new byte[0]));}
                }
                if("atelier.invalid".equals(uri.getHost())&&uri.getPath().startsWith("/stage-image/")){
                    try{return new WebResourceResponse("image/png",null,new FileInputStream(stageImageFile(Integer.parseInt(uri.getLastPathSegment()))));}catch(Exception e){return new WebResourceResponse("image/png",null,new ByteArrayInputStream(new byte[0]));}
                }
                if(!"https".equals(uri.getScheme())||!"atelier.invalid".equals(uri.getHost())||!(uri.getPath().startsWith("/thumb/")||uri.getPath().startsWith("/original/")||uri.getPath().startsWith("/frame/")))return null;
                try{
                    boolean original=uri.getPath().startsWith("/original/"),frame=uri.getPath().startsWith("/frame/");
                    String name=uri.getPath().substring(uri.getPath().indexOf("/",1)+1);if(frame)name="Card/Frame/000/TexturesLow/"+name;Asset asset=assets.get(name);
                    if(asset==null)throw new IOException("未知贴图");
                    File draft=original?null:staged.get(asset.hash);File cache=new File(getCacheDir(),"web-thumb-"+channelCacheTag()+asset.hash+"-"+(original?"original":draft==null?"0":Long.toString(draft.lastModified()))+".png");
                    synchronized(MainActivity.this){
                        if(cache.length()==0){
                            android.graphics.Bitmap bitmap=previewBitmap(asset,original);
                            android.graphics.Bitmap small=null;
                            File temp=null;
                            try{
                                double scale=Math.min((frame?256d:512d)/bitmap.getWidth(),1024d/bitmap.getHeight());
                                int w=Math.max(1,(int)Math.round(bitmap.getWidth()*scale));
                                int h=Math.max(1,(int)Math.round(bitmap.getHeight()*scale));
                                small=android.graphics.Bitmap.createScaledBitmap(bitmap,w,h,true);
                                temp=File.createTempFile("preview-", ".tmp", getCacheDir());
                                try(OutputStream out=new FileOutputStream(temp)){
                                    if(!small.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out))throw new IOException("保存缩略图失败");
                                }
                                if(!temp.renameTo(cache))throw new IOException("更新缩略图失败");
                            }finally{
                                if(temp!=null)temp.delete();
                                if(small!=null&&small!=bitmap)small.recycle();
                                bitmap.recycle();
                            }
                        }
                    }
                    WebResourceResponse response=new WebResourceResponse("image/png",null,new FileInputStream(cache));Map<String,String> headers=new HashMap<>();headers.put("Access-Control-Allow-Origin","*");headers.put("Cache-Control","no-store");response.setResponseHeaders(headers);return response;
                }catch(Exception|UnsatisfiedLinkError|OutOfMemoryError e){
                    diagnostics.record("WARN","preview",uri.getPath(),e);
                    return new WebResourceResponse("image/png",null,new ByteArrayInputStream(new byte[0]));}
            }
        });
        pages.addView(libraryWeb);libraryWeb.loadUrl("file:///android_asset/"+filename);
    }
    private void render(){
        if(selected==0)showLibrary();else showWeb("detail.html","cards");
    }
    private void updateControls(){
        if(libraryWeb!=null||!screen.equals("cards")||selected==0||source==null)return;
        source.setEnabled(!busy);output.setEnabled(!busy);query.setEnabled(master!=null&&!busy);export.setEnabled(dirty&&!busy);
        status.setText(busy?"正在处理资源…":master==null?"请在设置中直接选择游戏 files 目录，受限时使用 Shizuku 读取。":
            "已读取 "+catalog.length+" 张卡牌 · 已编辑 "+changed.size()+" 张");
    }
    private void filterPanel(){
        if(master==null)return;
        LinearLayout panel=stack();panel.setPadding(dp(20),0,dp(20),0);
        panel.addView(button("分类",this::pickCardType));
        addFilter(panel,"费用",new String[]{"全部","0","1","2","3","4","5","6","7","8+"},costFilter+1,n->costFilter=n-1);
        addFilter(panel,"职业",new String[]{"全部","中立","精灵","皇家护卫","巫师","龙族","梦魔","主教","超越者"},jobFilter+1,n->jobFilter=n-1);
        addFilter(panel,"稀有度",new String[]{"全部","铜卡","银卡","金卡","虹卡"},rarityFilter+1,n->rarityFilter=n-1);
        List<String> packs=new ArrayList<>(new TreeSet<>(master.packs.values()));packs.add(0,"全部");
        addFilter(panel,"卡包",packs.toArray(new String[0]),packFilter.isEmpty()?0:packs.indexOf(packFilter),n->packFilter=n==0?"":packs.get(n));
        panel.addView(button("重置筛选",()->{costFilter=-1;jobFilter=-1;rarityFilter=-1;packFilter="";cardType=0;alternateOnly=false;modifiedOnly=false;page=0;render();}));
        new AlertDialog.Builder(this).setTitle("筛选卡牌").setView(panel).setPositiveButton("完成",(d,w)->{page=0;showCards();}).show();
    }
    private void addFilter(LinearLayout panel,String label,String[] options,int current,java.util.function.IntConsumer apply){
        panel.addView(button(label+" · "+options[Math.max(0,current)],()->new AlertDialog.Builder(this).setTitle(label).setSingleChoiceItems(options,current,(d,n)->{apply.accept(n);page=0;showCards();d.dismiss();}).setNegativeButton("取消",null).show()));
    }
    private void pickCardType(){
        String[] labels={"全部","随从","法术","护符"};

        new AlertDialog.Builder(this).setTitle("卡牌分类").setSingleChoiceItems(labels,cardType,(dialog,choice)->{
            cardType=choice;page=0;showCards();dialog.dismiss();
        }).setNegativeButton("取消",null).show();
    }
    private void showCards(){
        if(libraryWeb!=null||!screen.equals("cards")||selected==0||results==null)return;
        results.removeAllViews();if(master==null)return;
        String filter=lastQuery.trim().toLowerCase(Locale.ROOT);
        List<Long> matches=new ArrayList<>();
        for(long id:catalog){
            String name=master.name(id);
            if(!name.toLowerCase(Locale.ROOT).contains(filter)&&!Long.toString(id).contains(filter))continue;
            int type=master.types.getOrDefault(id,0);
            int category=type==1?1:type==4?2:type==2||type==3?3:0;
            if(cardType!=0&&category!=cardType)continue;
            if(costFilter>=0&&Math.min(8,master.costs.getOrDefault(id,0))!=costFilter)continue;
            if(jobFilter>=0&&master.jobs.getOrDefault(id,0)!=jobFilter)continue;
            if(rarityFilter>=0&&master.rarities.getOrDefault(id,1)!=rarityFilter+1)continue;
            if(!packFilter.isEmpty()&&!packFilter.equals(master.packs.get(id)))continue;
            if(alternateOnly&&!alternates.containsKey(master.artwork.get(id)))continue;
            if(modifiedOnly&&!changed.contains(id)&&!appliedOwners.contains(id))continue;
            matches.add(id);
        }
        int pages=Math.max(1,(matches.size()+39)/40);
        page=Math.min(page,pages-1);
        int columns=getResources().getConfiguration().screenWidthDp>=1000?3:2;
        LinearLayout line=null;int cell=0;
        for(long id:matches.subList(page*40,Math.min((page+1)*40,matches.size()))){
            if(cell%columns==0){line=new LinearLayout(this);results.addView(line);}
            LinearLayout tile=stack();tile.setBackground(outline());tile.setPadding(dp(10),dp(10),dp(10),dp(12));
            android.widget.ImageView image=new android.widget.ImageView(this);image.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);tile.addView(image,new LinearLayout.LayoutParams(-1,dp(95)));
            Asset face=assets.get("Assets/_Wizard2Resources/Card/Textures/"+master.artwork.get(id));if(face!=null)thumbnail(face,image);
            TextView label=text(master.name(id),16);label.setTypeface(null,android.graphics.Typeface.BOLD);label.setPadding(0,dp(10),0,0);tile.addView(label);tile.addView(text(Long.toString(id),12));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.setMargins(dp(4),dp(6),dp(4),dp(6));line.addView(tile,lp);
            tile.setOnClickListener(v->{selected=id;if(!split())render();else{showCards();showEditor();}});
            cell++;
        }
        if(line!=null&&cell%columns!=0)for(int i=cell%columns;i<columns;i++)line.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        if(matches.isEmpty())results.addView(text("没有匹配的卡牌",15));
        if(pages>1){
            LinearLayout pagination=new LinearLayout(this);
            Button previous=button("上一页",()->{page--;showCards();cardScroll.scrollTo(0,0);});
            Button next=button("下一页",()->{page++;showCards();cardScroll.scrollTo(0,0);});
            previous.setEnabled(page>0);next.setEnabled(page+1<pages);
            pagination.addView(previous);pagination.addView(text((page+1)+" / "+pages,14));pagination.addView(next);
            results.addView(pagination);
        }
    }
    private void showEditor(){
        if(libraryWeb!=null||!screen.equals("cards")||selected==0||editor==null)return;
        editor.removeAllViews();if(selected==0||master==null)return;
        editor.addView(text(master.name(selected),21));
        EditText name=new EditText(this);name.setSingleLine();name.setText(master.name(selected));name.setHint("自定义卡名");editor.addView(name);
        editor.addView(button("暂存卡名",()->{
            if(busy)return;
            try{
                String next=name.getText().toString().trim();
                if(next.equals(master.name(selected)))return;
                master.rename(selected,next);changed.add(selected);dirty=true;
                updateControls();showCards();showEditor();
                ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(name.getWindowToken(),0);
            }catch(Exception e){error(e);}
        }));
        editor.addView(button("恢复默认卡名",()->{
            if(busy)return;
            try{
                String original=master.originalLabels.get(master.cardKeys.get(selected));
                if(!original.equals(master.name(selected))){master.rename(selected,original);recordFieldChange(selected);}
                showEditor();
            }catch(Exception e){error(e);}
        }));
        if(alternates.containsKey(master.artwork.get(selected)))editor.addView(button("替换异画卡图与取景",()->pickAlternate(selected)));
        Asset audio=voiceAsset(selected);if(audio!=null)editor.addView(button("动作语音",()->selectVoice(audio)));
        editor.addView(text("卡面与衍生图像",22));
        String[] faceIds={master.artwork.get(selected),master.artwork.get(master.evolved.get(selected))};
        for(int n=0;n<faceIds.length;n++){
            String faceId=faceIds[n];if(faceId==null)continue;
            String[] paths={"Assets/_Wizard2Resources/Card/Textures/"+faceId,"Card/Header/log_"+faceId,"Card/IconCrest/CRT_"+faceId,"UI/Emblem/utx_tex_em_"+faceId};
            String[] labels={"卡面","预览横幅 / 记牌器小图","纹章","信仰"};
            for(int k=0;k<paths.length;k++){
                Asset asset=assets.get(paths[k]);if(asset==null)continue;
                String label=(n==0?"进化前":"进化后")+" · "+labels[k];
                LinearLayout tile=stack();tile.setPadding(dp(12),dp(12),dp(12),dp(12));tile.setBackground(outline());
                android.widget.ImageView preview=new android.widget.ImageView(this);preview.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);tile.addView(preview,new LinearLayout.LayoutParams(-1,dp(k==0?240:90)));thumbnail(asset,preview);
                tile.addView(text(label,18));tile.setOnClickListener(v->previewTexture(asset,label));
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.setMargins(0,dp(12),0,dp(12));editor.addView(tile,lp);
            }
        }
        editor.addView(button("更多异画和图像",this::chooseTexture));
        if(master.types.getOrDefault(selected,0)==1){
            editor.addView(button("战场取景",()->new AlertDialog.Builder(this)
                .setTitle("战场取景").setItems(new String[]{"常态","进化","超进化"},(d,state)->editField(selected,state)).show()));
        }
    }
    private void editField(long card,int state){
        if(busy)return;
        try{
            float[] values=master.field(card,state,false);
            LinearLayout fields=stack();
            fields.setPadding(dp(20),dp(8),dp(20),0);
            String[] labels={"取景宽度","取景高度","水平偏移","垂直偏移"};
            EditText[] inputs=new EditText[4];
            for(int i=0;i<4;i++){
                LinearLayout row=new LinearLayout(this);
                row.addView(text(labels[i],14),new LinearLayout.LayoutParams(0,-2,1));
                inputs[i]=new EditText(this);
                inputs[i].setSingleLine();
                inputs[i].setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL|android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
                inputs[i].setText(Float.toString(values[i]));
                row.addView(inputs[i],new LinearLayout.LayoutParams(0,-2,1));
                fields.addView(row);
            }
            ScrollView scroll=new ScrollView(this);scroll.addView(fields);
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle(new String[]{"常态取景","进化取景","超进化取景"}[state])
                .setView(scroll).setNegativeButton("取消",null).setNeutralButton("恢复默认位置",null).setPositiveButton("保存取景",null).create();
            dialog.show();
            dialog.getButton(-3).setOnClickListener(v->{
                try{master.setField(card,state,null);recordFieldChange(card);dialog.dismiss();}
                catch(Exception e){error(e);}
            });
            dialog.getButton(-1).setOnClickListener(v->{
                try{
                    float[] next=new float[4];
                    for(int i=0;i<4;i++)next[i]=Float.parseFloat(inputs[i].getText().toString());
                    master.setField(card,state,next);recordFieldChange(card);dialog.dismiss();
                }catch(NumberFormatException e){Toast.makeText(this,"请输入完整的小数",Toast.LENGTH_SHORT).show();}
                catch(Exception e){error(e);}
            });
        }catch(Exception e){error(e);}
    }
    private void recordFieldChange(long card){recordFieldChange(card,true);}
    private void recordFieldChange(long card,boolean reload){
        diagnostics.record("INFO","card","草稿更改；card="+card+"; resources="+staged.size(),null);
        if(card!=0)changed.add(card);dirty=true;if(master!=null&&!master.labelsEdited()&&!master.fieldsEdited()&&staged.isEmpty()){changed.clear();dirty=false;}updateControls();showCards();if(reload&&screen.equals("cards")&&selected!=0)render();
    }
    private void pick(int request){
        if(request==GAME){
            new AlertDialog.Builder(this).setTitle("读取游戏目录").setItems(new String[]{"直接填写游戏目录","通过 Shizuku 读取","MT 管理器选择目录","系统目录选择器"},(d,n)->{
                if(n<2)gamePathDialog(n==1);
                else if(n==2){Intent launch=getPackageManager().getLaunchIntentForPackage("bin.mt.plus");if(launch==null)error(new IOException("设备上未安装 MT 管理器"));else{startActivity(launch);gamePathDialog(true);}}
                else systemDirectory(request);
            }).setNegativeButton("取消",null).show();return;
        }
        new AlertDialog.Builder(this).setTitle(request==BACKUP?"选择备份目录":"选择导出目录").setItems(new String[]{"系统目录选择器","打开 MT 管理器查看目录"},(d,n)->{
            if(n==0)systemDirectory(request);else openMtDirectoryHelp(request);
        }).setNegativeButton("取消",null).show();
    }
    private void systemDirectory(int request){
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent,request);
    }
    private void openMtDirectoryHelp(int request){
        Intent launch=getPackageManager().getLaunchIntentForPackage("bin.mt.plus");
        if(launch==null){error(new IOException("设备上未安装 MT 管理器"));return;}
        startActivity(launch);
        EditText input=new EditText(this);input.setSingleLine();input.setText(prefs().getString(request==BACKUP?"backupDirectory":"exportDirectory",request==BACKUP?"/storage/emulated/0/Download/影之工坊备份":"/storage/emulated/0/Download/影之工坊"));
        LinearLayout panel=stack();panel.setPadding(dp(20),0,dp(20),0);panel.addView(text("在 MT 查看目标文件夹，返回工坊后填写或粘贴目录。共享目录通过 Shizuku 写入导出的 ZIP。",15));panel.addView(input);
        new AlertDialog.Builder(this).setTitle(request==BACKUP?"MT 备份目录":"MT 导出目录").setView(panel).setPositiveButton("保存",(d,w)->{
            String path=input.getText().toString().trim();
            try{String canonical=new File(path).getCanonicalPath();if(!canonical.startsWith("/storage/emulated/0/")||canonical.startsWith("/storage/emulated/0/Android/"))throw new IOException("请选择共享存储中的导出文件夹");
                Runnable save=()->{prefs().edit().putString(request==BACKUP?"backupDirectory":"exportDirectory",canonical).putString(request==BACKUP?"backup":"output",Uri.fromFile(new File(canonical)).toString()).apply();settingsDialog();if(request==OUTPUT&&exportAfterPick){exportAfterPick=false;exportZip();}};
                if(gameReader!=null&&gameReader.isBinderAlive())save.run();
                else{
                    if(!rikka.shizuku.Shizuku.pingBinder())throw new IOException("请先启动 Shizuku");
                    afterShizuku=save;
                    if(rikka.shizuku.Shizuku.checkSelfPermission()==android.content.pm.PackageManager.PERMISSION_GRANTED)bindGameReader();else rikka.shizuku.Shizuku.requestPermission(410);
                }
            }catch(Exception e){error(e);}
        }).setNegativeButton("取消",null).setNeutralButton("改用系统授权",(d,w)->systemDirectory(request)).show();
    }
    private OutputStream exportOutput(Uri target)throws IOException{
        if(!"file".equals(target.getScheme()))return getContentResolver().openOutputStream(target,"w");
        if(gameReader==null||!gameReader.isBinderAlive())throw new IOException("Shizuku 已断开，请重新连接游戏目录或重新选择导出目录");
        android.os.Parcel data=android.os.Parcel.obtain(),reply=android.os.Parcel.obtain();
        try{
            data.writeInterfaceToken(GameReadService.TOKEN);data.writeString(target.getPath());
            if(!gameReader.transact(2,data,reply,0))throw new IOException("导出服务不兼容");
            reply.readException();
            return new android.os.ParcelFileDescriptor.AutoCloseOutputStream(android.os.ParcelFileDescriptor.CREATOR.createFromParcel(reply));
        }catch(Exception e){throw new IOException(e.getMessage(),e);}
        finally{data.recycle();reply.recycle();}
    }
    private void discardExport(Uri target)throws Exception{
        if(!"file".equals(target.getScheme())){DocumentsContract.deleteDocument(getContentResolver(),target);return;}
        if(gameReader==null)return;
        android.os.Parcel data=android.os.Parcel.obtain(),reply=android.os.Parcel.obtain();
        try{data.writeInterfaceToken(GameReadService.TOKEN);data.writeString(target.getPath());gameReader.transact(3,data,reply,0);reply.readException();}
        finally{data.recycle();reply.recycle();}
    }
    private void launchMt(String mime,int request){
        Intent intent=new Intent(Intent.ACTION_GET_CONTENT).setType(mime).addCategory(Intent.CATEGORY_OPENABLE).setPackage("bin.mt.plus");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{startActivityForResult(intent,request);}catch(ActivityNotFoundException e){error(new IOException("未找到 MT 管理器的文件选择接口，请确认已安装最新版 MT"));}
    }
    private void selectFile(String mime,int request){
        Intent intent=new Intent(Intent.ACTION_GET_CONTENT);intent.setType(mime);intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);launchPicker(intent,request);
    }
    private void launchPicker(Intent base,int request){
        new AlertDialog.Builder(this).setTitle("选择文件管理器").setItems(new String[]{"MT 管理器","系统文件选择器"},(d,n)->{
            if(n==0)launchMt(base.getType(),request);
            else startActivityForResult(Intent.createChooser(base,"选择文件"),request);
        }).setNegativeButton("取消",null).show();
    }
    @Override protected void onActivityResult(int request,int result,Intent intent){
        super.onActivityResult(request,result,intent);
        if(result!=RESULT_OK||intent==null||intent.getData()==null){
            if(request==OUTPUT)exportAfterPick=false;
            return;
        }
        if(request==DIAGNOSTICS){writeDiagnostics(intent.getData(),diagnosticDescription);return;}
        if(request==NAMES){importNames(intent.getData());return;}
        if(request==VOICE){stageVoice(intent.getData());return;}
        if(request==IMAGE){stageImage(intent.getData());return;}
        if(request==STAGE_IMAGE){cropStage(intent.getData());return;}
        Uri folder=intent.getData();
        try{
            int mask=intent.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            if(!DocumentsContract.isTreeUri(folder))throw new IOException("请选择可授权的目录。当前管理器没有返回目录授权，请使用系统目录选择器。");
            getContentResolver().takePersistableUriPermission(folder,mask);
            if(request==GAME)load(folder);
            if(request==OUTPUT||request==BACKUP){
                if((mask&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==0)throw new IOException("此目录不支持写入，请换一个目录");
                prefs().edit().putString(request==BACKUP?"backup":"output",folder.toString()).apply();
                Toast.makeText(this,request==BACKUP?"已保存备份目录":"已保存导出目录",Toast.LENGTH_SHORT).show();if(screen.equals("settings"))settingsDialog();
                if(request==OUTPUT&&exportAfterPick){exportAfterPick=false;exportZip();}
            }
        }catch(Exception e){error(e);}
    }
    private Uri child(Uri tree,String parent,String name)throws IOException {
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent);
        String[] columns={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME};
        try(Cursor cursor=getContentResolver().query(children,columns,null,null,null)){
            while(cursor!=null&&cursor.moveToNext())if(name.equals(cursor.getString(1)))
                return DocumentsContract.buildDocumentUriUsingTree(tree,cursor.getString(0));
        }
        throw new FileNotFoundException("未找到 "+name);
    }
    private void load(Uri tree){
        diagnostics.record("INFO","index","读取游戏索引；shizuku="+(gameReader!=null),null);
        if(busy)return;
        busy=true;updateControls();
        loading=new ProgressDialog(this);loading.setMessage("正在读取游戏资源…");loading.setIndeterminate(true);loading.setCancelable(false);loading.show();
        worker.execute(()->{
            try{
                File db=File.createTempFile("asset-index",".db",getCacheDir());
                String hash;Map<String,Asset> found=new HashMap<>();Map<String,List<String>> foundDependencies=new HashMap<>();
                try{
                    try(InputStream in=resourceInput(tree,"meta");OutputStream out=new FileOutputStream(db)){copy(in,out);}
                    try(SQLiteDatabase sqlite=SQLiteDatabase.openDatabase(db.getPath(),null,SQLiteDatabase.OPEN_READONLY);
                        Cursor c=sqlite.rawQuery("SELECT h FROM a WHERE n=?",new String[]{"Master/mastermemory.bytes"})){
                        if(!c.moveToFirst())throw new IOException("索引缺少卡牌主数据");
                        hash=c.getString(0);
                        try(Cursor textures=sqlite.rawQuery("SELECT n,h,e FROM a",null)){
                            while(textures.moveToNext()){
                                String path=textures.getString(0),file=textures.getString(1);
                                if(file!=null&&file.matches("[A-Za-z0-9]{16,128}"))found.put(path,new Asset(path,file,textures.getLong(2)));
                            }
                        }
                        try(Cursor deps=sqlite.rawQuery("SELECT a.n,b.n FROM r JOIN a ON a.i=r.f JOIN a b ON b.i=r.t",null)){
                            while(deps.moveToNext())foundDependencies.computeIfAbsent(deps.getString(0),k->new ArrayList<>()).add(deps.getString(1));
                        }
                    }
                }finally{db.delete();}
                if(!hash.matches("[A-Za-z0-9]{16,128}"))throw new IOException("资源索引包含无效文件名");
                ByteArrayOutputStream buffer=new ByteArrayOutputStream();
                try(InputStream in=resourceInput(tree,"dat/"+hash.substring(0,2)+"/"+hash)){copy(in,buffer);}catch(IOException e){throw new IOException("当前游戏目录缺少索引对应的卡牌主数据。请确认官服/B服选择正确，进入对应游戏完成资源下载后重试。",e);}
                MasterTable loaded=new MasterTable(buffer.toByteArray());
                // Third-party changes can keep the same catalog hash across launches.
                String cachePrefix="web-thumb-"+(GameDirectories.bili(tree.getPath())?"bili-":"");
                File[] stale=getCacheDir().listFiles();
                if(stale!=null)for(File f:stale){
                    String file=f.getName();
                    if(file.startsWith(cachePrefix)&&file.endsWith(".png")&&
                       (GameDirectories.bili(tree.getPath())||!file.startsWith("web-thumb-bili-")))f.delete();
                }
                runOnUiThread(()->{
                    assets.clear();assets.putAll(found);resourceDependencies.clear();resourceDependencies.putAll(foundDependencies);indexAlternates();sourceTree=tree;persistentBackups=null;cachedSkyShader=null;cachedSkyHash=null;
                    for(File f:staged.values())f.delete();staged.clear();
                    if(loading!=null){loading.dismiss();loading=null;}
                    master=loaded;indexStyleAlternates();resourceHash=hash;selected=0;page=0;dirty=false;changed.clear();refreshAppliedOwners();libraryState="";
                    android.util.Log.i("Atelier","Game resources loaded");
                    catalog=loaded.catalogGroups.keySet().stream().sorted().mapToLong(Long::longValue).toArray();
                    prefs().edit().putString("source",tree.toString()).putString("gameDirectory",tree.getPath()).apply();busy=false;updateControls();showCards();showEditor();if(screen.equals("settings"))settingsDialog();else if(screen.equals("background"))backgroundPage();else if(screen.equals("cards"))render();
                });
            }catch(OutOfMemoryError e){
                diagnostics.record("ERROR","memory","读取索引时 Java 堆内存不足",e);
                runOnUiThread(()->{if(loading!=null){loading.dismiss();loading=null;}busy=false;updateControls();error(new IOException("读取游戏资源时应用内存不足，请重启工坊后重试。此次未写入游戏。",e));});
            }catch(Exception e){runOnUiThread(()->{if(loading!=null){loading.dismiss();loading=null;}busy=false;updateControls();error(e);});}
        });
    }
    private static void copy(InputStream in,OutputStream out)throws IOException{
        if(in==null)throw new IOException("无法打开资源文件");
        byte[] buffer=new byte[65536];
        for(int n;(n=in.read(buffer))!=-1;)out.write(buffer,0,n);
    }
    private void pickNames(){
        if(busy||master==null)return;
        selectFile("*/*",NAMES);
    }
    private void importNames(Uri uri){
        diagnostics.record("INFO","config","选择导入配置；provider="+uri.getAuthority(),null);
        if(busy||master==null)return;
        busy=true;updateControls();worker.execute(()->{
            File file=null;Map<String,File> pending=new LinkedHashMap<>();
            try{
                file=File.createTempFile("config-",".zip",getCacheDir());
                try(InputStream in=getContentResolver().openInputStream(uri);OutputStream out=new FileOutputStream(file)){copy(in,out);}
                MasterTable draft=master.copyForEdit();Set<Long> owners=new LinkedHashSet<>();
                try(ZipFile zip=new ZipFile(file)){
                    if(zip.getEntry("atelier-android.json")!=null){importAndroidConfiguration(zip);return;}
                    org.json.JSONArray items=new org.json.JSONArray(zipText(zip,"manifest",8*1024*1024));
                    for(int i=0;i<items.length();i++){
                        JSONObject item=items.getJSONObject(i);
                        String kind=item.getString("kind");
                        String resource=item.getString("name");long card=Long.parseLong(item.getString("owner"));
                        if(!draft.cardKeys.containsKey(card))throw new IOException("缺少卡牌："+card);
                        if(kind.equals("resource")&&item.has("image")||kind.equals("voice")){
                            String path=resource.replace("sound/Windows/","sound/Android/");
                            Asset target=assets.get(path);if(target==null)throw new IOException("安卓版缺少资源："+path);
                            byte[] packed;
                            if(kind.equals("voice")){
                                org.json.JSONArray media=item.getJSONArray("media");
                                if(!media.isNull(1))throw new IOException("尚不支持嵌入式语音轨");
                                VoiceBank baseBank=new VoiceBank(readAsset(target));
                                File previous=pending.get(target.hash);
                                VoiceBank bank=new VoiceBank(previous==null?current(target):java.nio.file.Files.readAllBytes(previous.toPath()));
                                int n=0;while(n<bank.clips.size()&&bank.clips.get(n).id!=media.getLong(0))n++;
                                if(n==bank.clips.size())throw new IOException("当前语音包缺少配置对应的音轨");
                                packed=bank.replace(n,zipBytes(zip,String.valueOf(i),32*1024*1024));
                            }else{
                                byte[] png=zipBytes(zip,item.getString("image"),16*1024*1024);
                                android.graphics.BitmapFactory.Options bounds=new android.graphics.BitmapFactory.Options();bounds.inJustDecodeBounds=true;
                                android.graphics.BitmapFactory.decodeByteArray(png,0,png.length,bounds);
                                if(bounds.outWidth<1||bounds.outHeight<1||(long)bounds.outWidth*bounds.outHeight>16000000)throw new IOException("配置贴图尺寸无效");
                                android.graphics.Bitmap image=android.graphics.BitmapFactory.decodeByteArray(png,0,png.length);
                                if(image==null)throw new IOException("配置贴图损坏");
                                byte[] key=assetKey();try{packed=packBitmap(image,texture(target,key),key,target);syncLayerCopies(target,image,key,pending);}finally{image.recycle();}
                            }
                            File temp=File.createTempFile("import-",".dat",getCacheDir());
                            File previous=pending.put(target.hash,temp);if(previous!=null)previous.delete();
                            java.nio.file.Files.write(temp.toPath(),packed);
                            owners.add(card);continue;
                        }
                        if(!resource.equals("Master/mastermemory.bytes"))throw new IOException("此配置缺少可转换的资源："+resource);
                        Object value=new org.json.JSONTokener(zipText(zip,String.valueOf(i),4096)).nextValue();
                        if(kind.equals("card-name")){
                            if(!(value instanceof String))throw new IOException("卡名配置格式无效："+card);
                            draft.rename(card,(String)value);
                        }else if(kind.equals("summon-name")&&card==10734120){
                            if(!Objects.equals(draft.byLabel.get("ENT_107341200").get(1),value))throw new IOException("召唤物名称与卡名配置不一致");
                        }else if(kind.equals("field")){
                            org.json.JSONArray before=item.getJSONArray("before");
                            if(!(value instanceof org.json.JSONArray)||before.length()!=12||((org.json.JSONArray)value).length()!=12)throw new IOException("取景配置无效");
                            for(int state=0;state<3;state++){
                                float[] original=draft.field(card,state,true),next=new float[4];
                                for(int j=0;j<4;j++){
                                    
                                    next[j]=(float)((org.json.JSONArray)value).getDouble(state*4+j);
                                }
                                int group=item.optInt("group",0);if(group==0)draft.setField(card,state,next);else{String art=variantArt(card,group);draft.setResourceField(master.resourceForArt.getOrDefault(art,Long.parseLong(art)),state,next);}
                            }
                        }else throw new IOException("此配置项暂未支持："+kind);
                        owners.add(card);
                    }
                }
                if(owners.isEmpty())throw new IOException("ZIP 中没有卡牌修改");
                runOnUiThread(()->{for(Map.Entry<String,File> e:pending.entrySet()){File prev=staged.put(e.getKey(),e.getValue());if(prev!=null)prev.delete();}
                    master=draft;changed.addAll(owners);busy=false;dirty=true;updateControls();showEditor();showCards();
                    Toast.makeText(this,"已导入 "+owners.size()+" 张卡的配置",Toast.LENGTH_SHORT).show();});
            }catch(Exception e){for(File f:pending.values())f.delete();runOnUiThread(()->{busy=false;updateControls();error(e);});}
            finally{if(file!=null)file.delete();}
        });
    }
    private static String zipText(ZipFile zip,String name,int limit)throws IOException{
        return new String(zipBytes(zip,name,limit),java.nio.charset.StandardCharsets.UTF_8);
    }
    private static byte[] zipBytes(ZipFile zip,String name,int limit)throws IOException{
        ZipEntry entry=zip.getEntry(name);
        if(entry==null||entry.getSize()<0||entry.getSize()>limit)throw new IOException("ZIP 配置项无效");
        try(DataInputStream in=new DataInputStream(zip.getInputStream(entry))){
            byte[] data=new byte[(int)entry.getSize()];in.readFully(data);
            return data;
        }
    }
    private synchronized CardBackups cardBackups()throws Exception{
        if(persistentBackups==null){File root=new File(channelFiles(),"original-card-resources");CardBackups next=new CardBackups(new File(root,"cn-android"));next.migrate(root);persistentBackups=next;}return persistentBackups;
    }
    private Uri createZip(Uri folder,String filename)throws IOException{
        if("file".equals(folder.getScheme()))return Uri.fromFile(new File(folder.getPath(),filename));
        Uri parent=DocumentsContract.buildDocumentUriUsingTree(folder,DocumentsContract.getTreeDocumentId(folder));
        Uri file=DocumentsContract.createDocument(getContentResolver(),parent,"application/zip",filename);
        if(file==null)throw new IOException("目录无法创建 ZIP");return file;
    }
    private static void zipEntry(ZipOutputStream zip,String path,byte[] bytes)throws IOException{
        zip.putNextEntry(new ZipEntry(path));zip.write(bytes);zip.closeEntry();
    }
    private Asset byHash(String hash)throws IOException{
        for(Asset asset:assets.values())if(asset.hash.equals(hash))return asset;
        throw new IOException("当前资源索引缺少备份对应文件，请使用相同游戏版本："+hash);
    }
    private Set<String> cardAssetHashes(long card){
        Set<String> result=new LinkedHashSet<>();
        Set<String> art=new HashSet<>();String base=master.artwork.get(card);
        if(base!=null){art.add(base);String evo=master.artwork.get(master.evolved.get(card));if(evo!=null)art.add(evo);art.addAll(master.styleArt.getOrDefault(card,Collections.emptyList()));}
        for(long linked:master.links.getOrDefault(card,Collections.emptySet())){
            String number=master.artwork.get(linked);if(number!=null)art.add(number);
        }
        Asset voice=voiceAsset(card);if(voice!=null)result.add(voice.hash);
        for(Asset asset:assets.values())for(String number:art){
            String stem=number.length()>2?number.substring(0,number.length()-2):number;
            boolean face=asset.path.equals("Assets/_Wizard2Resources/Card/Textures/"+number)||asset.path.equals("Assets/_Wizard2Resources/Card/Textures/"+number+"_front")||asset.path.equals("Assets/_Wizard2Resources/Card/Textures/"+number+"_back")||base!=null&&asset.path.startsWith("Assets/_Wizard2Resources/Card/Textures/"+base.substring(0,base.length()-2));
            boolean header=asset.path.equals("Card/Header/log_"+number)||base!=null&&asset.path.startsWith("Card/Header/log_"+base.substring(0,base.length()-2));
            if(asset.path.startsWith("Card/Materials/")||asset.path.startsWith("Card/MaterialsLow/")){String leaf=asset.path.substring(asset.path.lastIndexOf('/')+1);String premium=master.premiumArt.getOrDefault(number,Long.toString(Long.parseLong(number)+10));if(leaf.equals(number+"_M")||leaf.equals(premium+"_M")||base!=null&&leaf.startsWith(base.substring(0,base.length()-2)))result.add(asset.hash);}
            if(face)for(Asset low:layerCopies(asset.path))result.add(low.hash);
            if(face||header||asset.path.startsWith("Card/IconCrest/CRT_"+stem)||asset.path.startsWith("UI/Emblem/utx_tex_em_"+stem))result.add(asset.hash);
        }
        return result;
    }
    private String backupBeforeExport(CardBackups backups,MasterTable data)throws Exception{
        // First-seen blobs are durable app data, never a cache and never overwritten by later exports.
        backups.capture(resourceHash,data.bytes);
        for(String hash:staged.keySet())if(!backups.contains(hash))backups.capture(hash,readAsset(byHash(hash)));
        Map<Long,Set<String>> owners=new LinkedHashMap<>();
        for(long card:changed){
            Set<String> hashes=cardAssetHashes(card);hashes.retainAll(staged.keySet());hashes.add(resourceHash);owners.put(card,hashes);
        }
        String filename="影之工坊-自动备份-"+new java.text.SimpleDateFormat("yyyyMMdd-HHmmss-SSS",Locale.ROOT).format(new Date())+".zip";
        Uri folder=Uri.parse(prefs().getString("backup",prefs().getString("output",""))),doc=null;
        try{
            doc=createZip(folder,filename);
            try(OutputStream output=exportOutput(doc);ZipOutputStream zip=new ZipOutputStream(Objects.requireNonNull(output))){
                JSONObject manifest=new JSONObject().put("type","original-backup").put("master_hash",resourceHash).put("cards",new org.json.JSONArray(owners.keySet()));
                org.json.JSONArray files=new org.json.JSONArray();
                Set<String> hashes=new LinkedHashSet<>(staged.keySet());hashes.add(resourceHash);
                for(String hash:hashes){byte[] bytes=backups.read(hash);String path="dat/"+hash.substring(0,2)+"/"+hash;zipEntry(zip,path,bytes);files.put(new JSONObject().put("path",path).put("sha256",digest(bytes)));}
                manifest.put("files",files);zipEntry(zip,"backup.json",manifest.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            backups.record(owners);
            return filename;
        }catch(Exception e){if(doc!=null)try{discardExport(doc);}catch(Exception ignored){}throw new IOException("自动备份未完成，MOD 未导出："+e.getMessage(),e);}
    }
    private void confirmRestoreCard(){
        if(busy||master==null||selected==0)return;
        long card=selected;
        new AlertDialog.Builder(this).setTitle("恢复原卡牌数据")
            .setMessage("恢复「"+master.name(card)+"」首次备份的卡面、横幅、纹章、信仰、语音、卡名及战场取景，并生成单卡还原 ZIP。共享卡名引用会同步恢复。\n\n请先关闭游戏。确认后会直接写回游戏资源，尚未应用的该卡草稿也会清除。")
            .setNegativeButton("取消",null).setPositiveButton("确认恢复",(d,w)->restoreCardBackup(card)).show();
    }
    private void restoreCardBackup(long card){
        String output=prefs().getString("output","");
        if(output.isEmpty()){error(new IOException("请先在设置中选择导出目录"));return;}
        if(busy)return;busy=true;updateControls();
        ProgressDialog progress=ProgressDialog.show(this,"恢复原卡牌数据","正在核对备份并生成还原 ZIP…",true,false);
        worker.execute(()->{
            Uri doc=null;File localZip=null;
            try{
                CardBackups backups=cardBackups();Set<String> hashes=backups.hashes(card);
                if(hashes.isEmpty())throw new IOException("此卡没有原始资源备份");Set<String> indexed=new HashSet<>();for(Asset a:assets.values())indexed.add(a.hash);hashes.retainAll(indexed);hashes.add(resourceHash);
                byte[] disk;
                try(InputStream in=resourceInput(sourceTree,"dat/"+resourceHash.substring(0,2)+"/"+resourceHash);ByteArrayOutputStream out=new ByteArrayOutputStream()){copy(in,out);disk=out.toByteArray();}
                MasterTable baseline=new MasterTable(backups.contains(resourceHash)?backups.read(resourceHash):disk);
                MasterTable restored=new MasterTable(disk);restored.restoreCardFrom(baseline,card);
                MasterTable draft=master.rebaseEditsOnto(new MasterTable(restored.encode()),card);
                String filename="影之工坊-单卡还原-"+card+"-"+new java.text.SimpleDateFormat("yyyyMMdd-HHmmss-SSS",Locale.ROOT).format(new Date())+".zip";
                doc=createZip(Uri.parse(output),filename);
                localZip=File.createTempFile("card-restore-",".zip",getCacheDir());
                try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(localZip))){
                    org.json.JSONArray files=new org.json.JSONArray();
                    for(String hash:hashes){
                        byte[] bytes=hash.equals(resourceHash)?restored.encode():backups.read(hash);
                        if(!hash.equals(resourceHash))byHash(hash);
                        String path="dat/"+hash.substring(0,2)+"/"+hash;zipEntry(zip,path,bytes);files.put(path);
                    }
                    JSONObject manifest=new JSONObject().put("type","card-restore").put("card",Long.toString(card)).put("master_hash",resourceHash).put("files",files);
                    zipEntry(zip,"restore.json",manifest.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                try(InputStream in=new FileInputStream(localZip);OutputStream out=exportOutput(doc)){copy(in,out);}
                applyGameZip(Uri.fromFile(localZip));
                invalidateTextures(hashes);editJournal().removeCard(card,master.resourcesFor(card));AppliedResources applied=new AppliedResources(channelFiles());for(String hash:hashes)if(!hash.equals(resourceHash))applied.remove(byHash(hash).path);
                runOnUiThread(()->{
                    master=draft;refreshAppliedOwners();Set<String> remove=cardAssetHashes(card);remove.addAll(hashes);remove.remove(resourceHash);
                    for(String hash:remove){File file=staged.remove(hash);if(file!=null)file.delete();}
                    changed.remove(card);dirty=!staged.isEmpty()||master.labelsEdited()||master.fieldsEdited();
                    progress.dismiss();busy=false;updateControls();render();
                    new AlertDialog.Builder(this).setTitle("已恢复原卡牌数据").setMessage(filename+"\n\n已清除此卡草稿，备份仍然保留。原始数据已写回游戏，重新启动游戏即可生效。").setPositiveButton("确定",null).show();
                });
            }catch(Exception e){if(doc!=null)try{discardExport(doc);}catch(Exception ignored){}runOnUiThread(()->{progress.dismiss();busy=false;updateControls();error(e);});}finally{if(localZip!=null)localZip.delete();}
        });
    }
    private void startExport(boolean original){
        originalExport=original;exportZip();
    }
    private void exportZip(){
        String setting=prefs().getString("output","");
        if(setting.isEmpty()){exportAfterPick=true;pick(OUTPUT);return;}
        if(busy||!dirty){writeGame=false;return;}
        busy=true;updateControls();
        Uri tree=Uri.parse(setting);
        MasterTable data=master;String hash=resourceHash;boolean original=originalExport;
        ProgressDialog progress=new ProgressDialog(this);
        progress.setTitle(original?"正在导出还原 ZIP":"正在导出 MOD ZIP");
        progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);progress.setCancelable(false);
        progress.setMax(staged.size()+2);progress.show();
        worker.execute(()->{
            Uri doc=null;File localZip=null;
            try{
                CardBackups backups=cardBackups();
                String backupName=original?null:backupBeforeExport(backups,data);
                byte[] patch=original&&backups.contains(hash)?backups.read(hash):original?data.bytes:data.encode();
                boolean writeMaster=original?(data.labelsEdited()||data.fieldsEdited()):patch!=data.bytes;
                String relative="dat/"+hash.substring(0,2)+"/"+hash;
                JSONObject manifest=new JSONObject();
                String filename=(original?"影之工坊-原资源-":"影之工坊-MOD-")+new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",Locale.ROOT).format(new Date())+".zip";
                if("file".equals(tree.getScheme()))doc=Uri.fromFile(new File(tree.getPath(),filename));
                else{
                    Uri folder=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
                    doc=DocumentsContract.createDocument(getContentResolver(),folder,"application/zip",filename);
                }
                if(doc==null)throw new IOException("目录无法创建 ZIP");
                localZip=File.createTempFile("card-export-",".zip",getCacheDir());
                try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(localZip))){
                    if(writeMaster){
                        manifest.put("target",relative).put("original_sha256",digest(data.bytes)).put("replacement_sha256",digest(patch));
                        zip.putNextEntry(new ZipEntry(relative));zip.write(patch);zip.closeEntry();
                    }
                    runOnUiThread(()->progress.incrementProgressBy(1));
                    org.json.JSONArray textures=new org.json.JSONArray();
                    for(Map.Entry<String,File> entry:staged.entrySet()){
                        String name=entry.getKey(),path="dat/"+name.substring(0,2)+"/"+name;
                        zip.putNextEntry(new ZipEntry(path));
                        if(original){
                            Asset asset=null;
                            for(Asset candidate:assets.values())if(candidate.hash.equals(name)){asset=candidate;break;}
                            if(asset==null)throw new IOException("资源索引缺少 "+name);
                            zip.write(backups.contains(name)?backups.read(name):readAsset(asset));
                        }else try(InputStream in=new FileInputStream(entry.getValue())){copy(in,zip);}
                        runOnUiThread(()->progress.incrementProgressBy(1));
                        zip.closeEntry();textures.put(path);
                    }
                    org.json.JSONArray portable=new org.json.JSONArray();
                    if(!original)for(long card:changed){
                        String before=data.originalLabels.get(data.cardKeys.get(card)),after=data.name(card);
                        if(before==null||before.equals(after))continue;
                        zip.putNextEntry(new ZipEntry(String.valueOf(portable.length())));
                        zip.write(JSONObject.quote(after).getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
                        portable.put(new JSONObject().put("owner",String.valueOf(card)).put("name","Master/mastermemory.bytes").put("kind","card-name").put("before",before));
                        if(card==10734120){
                            zip.putNextEntry(new ZipEntry(String.valueOf(portable.length())));
                            zip.write(JSONObject.quote(after).getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
                            portable.put(new JSONObject().put("owner",String.valueOf(card)).put("name","Master/mastermemory.bytes").put("kind","summon-name").put("before",data.originalLabels.get("ENT_107341200")));
                        }
                    }
                    if(portable.length()>0){
                        zip.putNextEntry(new ZipEntry("manifest"));zip.write(portable.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
                    }
                    manifest.put("textures",textures);
                    zip.putNextEntry(new ZipEntry("manifest.json"));zip.write(manifest.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();
                }
                try(InputStream in=new FileInputStream(localZip);OutputStream out=exportOutput(doc)){copy(in,out);}
                boolean applied=writeGame;if(applied){applyGameZip(Uri.fromFile(localZip));if(!original){editJournal().master(data);AppliedResources resources=new AppliedResources(channelFiles());for(Map.Entry<String,File> e:staged.entrySet()){Asset asset=byHash(e.getKey());long owner=0;for(long card:changed)if(cardAssetHashes(card).contains(asset.hash)){owner=card;break;}recordApplied(resources,asset.path,asset.seed,owner,new FileInputStream(e.getValue()));}}}writeGame=false;
                Set<String> written=new HashSet<>(staged.keySet());MasterTable committed=applied?new MasterTable(data.encode()):data;
                if(applied)invalidateTextures(written);
                runOnUiThread(()->{if(applied){master=committed;for(File file:staged.values())file.delete();staged.clear();changed.clear();dirty=false;refreshAppliedOwners();if(screen.equals("cards"))render();}progress.setProgress(progress.getMax());progress.dismiss();busy=false;updateControls();new AlertDialog.Builder(this).setTitle(applied?"已备份并写入游戏":original?"已导出还原 ZIP":"已导出 MOD")
                    .setMessage(filename+(backupName==null?"":"\n\n原始文件已自动备份：\n"+backupName)+(applied?"\n\n重新启动游戏即可生效。":"\n\n按 ZIP 中的 dat 路径手动替换游戏文件。")).setPositiveButton("确定",null).show();});
            }catch(Exception e){
                runOnUiThread(progress::dismiss);
                writeGame=false;
                if(doc!=null)try{discardExport(doc);}catch(Exception ignored){}
                runOnUiThread(()->{busy=false;updateControls();error(e);});
            }finally{if(localZip!=null)localZip.delete();}
        });
    }
    private static String digestStream(InputStream in,long limit)throws Exception{MessageDigest sha=MessageDigest.getInstance("SHA-256");byte[] buffer=new byte[65536];int n;long count=0;while((n=in.read(buffer))!=-1){count+=n;if(count>limit)throw new IOException("配置资源过大");sha.update(buffer,0,n);}StringBuilder hex=new StringBuilder();for(byte b:sha.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));return hex.toString();}
    private static String digest(byte[] data)throws Exception{
        StringBuilder hex=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(data))hex.append(String.format(Locale.ROOT,"%02x",b&255));
        return hex.toString();
    }
    private void restoreAllChanges(){
        if(busy||master==null)return;
        new AlertDialog.Builder(this).setTitle("一键还原所有更改").setMessage("将还原卡牌、背景和主界面的当前版本备份，并清除未应用草稿及保存的恢复配置。原始备份会保留。请先关闭游戏。").setNegativeButton("取消",null).setPositiveButton("还原",(d,w)->{
            busy=true;worker.execute(()->{File payload=null;try{
                CardBackups backups=cardBackups();AppliedResources applied=new AppliedResources(channelFiles());JSONObject index=applied.index();Set<String> names=new LinkedHashSet<>();
                for(Iterator<String> it=index.keys();it.hasNext();){String name=it.next();Asset a=assets.get(name);if(a!=null&&backups.contains(a.hash))names.add(name);}
                for(long owner:backups.owners())for(String hash:backups.hashes(owner))try{Asset a=byHash(hash);if(!a.path.equals("Master/mastermemory.bytes"))names.add(a.path);}catch(IOException ignored){}
                Asset main=assets.get("Master/mastermemory.bytes");byte[] current=readAsset(main);MasterTable next=new MasterTable(current),baseline=new MasterTable(backups.contains(main.hash)?backups.read(main.hash):current);EditJournal.restore(editJournal().read(),next,baseline);
                payload=File.createTempFile("restore-all-",".zip",getCacheDir());
                try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(payload))){for(String name:names){Asset asset=assets.get(name);zipEntry(zip,"dat/"+asset.hash.substring(0,2)+"/"+asset.hash,backups.read(asset.hash));}if(next.labelsEdited()||next.fieldsEdited())zipEntry(zip,"dat/"+main.hash.substring(0,2)+"/"+main.hash,next.encode());}
                if(!names.isEmpty()||next.labelsEdited()||next.fieldsEdited())applyGameZip(Uri.fromFile(payload));
                applied.clear();editJournal().write(new JSONObject().put("schema",1));List<String> hashes=new ArrayList<>();for(String name:names)hashes.add(assets.get(name).hash);invalidateTextures(hashes);MasterTable updated=new MasterTable(next.encode());
                runOnUiThread(()->{master=updated;for(File f:staged.values())f.delete();staged.clear();changed.clear();appliedOwners.clear();dirty=false;busy=false;updateControls();settingsDialog();new AlertDialog.Builder(this).setTitle("已还原所有更改").setMessage("当前版本原始资源已恢复，备份仍保留。重启游戏查看。").setPositiveButton("确定",null).show();});
            }catch(Exception e){runOnUiThread(()->{busy=false;error(e);});}finally{if(payload!=null)payload.delete();}});
        }).show();
    }

    private void exportConfiguration(long single){
        if(busy||master==null)return;busy=true;worker.execute(()->{Uri doc=null;try{
            AppliedResources applied=new AppliedResources(channelFiles());JSONObject stored=applied.index(),edits=editJournal().snapshot(master);Map<String,File> files=new LinkedHashMap<>();Map<String,JSONObject> rows=new LinkedHashMap<>();
            for(Iterator<String> it=stored.keys();it.hasNext();){String name=it.next();JSONObject row=stored.getJSONObject(name);long owner=Long.parseLong(row.getString("owner"));if(single!=0&&owner!=single)continue;files.put(name,applied.blob(row));rows.put(name,row);}
            Set<String> singleHashes=single==0?Collections.emptySet():cardAssetHashes(single);
            for(Map.Entry<String,File> e:staged.entrySet()){if(single!=0&&!singleHashes.contains(e.getKey()))continue;Asset asset=byHash(e.getKey());files.put(asset.path,e.getValue());rows.put(asset.path,new JSONObject().put("seed",Long.toString(asset.seed)).put("owner",Long.toString(single==0?selected:single)).put("sha256",digest(java.nio.file.Files.readAllBytes(e.getValue().toPath()))));}
            if(single!=0){JSONObject names=new JSONObject(),fields=new JSONObject();Set<Long> owners=new HashSet<>(master.catalogGroups.getOrDefault(single,Collections.singletonList(single)));JSONObject allNames=edits.optJSONObject("names"),allFields=edits.optJSONObject("fields");if(allNames!=null)for(long owner:owners)if(allNames.has(Long.toString(owner)))names.put(Long.toString(owner),allNames.get(Long.toString(owner)));if(allFields!=null)for(long resource:master.resourcesFor(single))if(allFields.has(Long.toString(resource)))fields.put(Long.toString(resource),allFields.get(Long.toString(resource)));edits=new JSONObject().put("schema",1).put("names",names).put("fields",fields);}
            String output=prefs().getString("output","");if(output.isEmpty())output="file:///storage/emulated/0/Download/影之工坊";
            doc=createZip(Uri.parse(output),"影之工坊-"+(single==0?"所有更改":"单卡-"+single)+"-"+System.currentTimeMillis()+".zip");
            org.json.JSONArray manifest=new org.json.JSONArray();JSONObject pack=new JSONObject().put("format","atelier-android").put("schema",1).put("version","1.1").put("edits",edits).put("resources",manifest);
            try(ZipOutputStream zip=new ZipOutputStream(exportOutput(doc))){int index=0;for(Map.Entry<String,File> e:files.entrySet()){String file="resources/"+index++;JSONObject row=new JSONObject(rows.get(e.getKey()).toString()).put("name",e.getKey()).put("file",file);row.remove("blob");manifest.put(row);zip.putNextEntry(new ZipEntry(file));try(InputStream in=new FileInputStream(e.getValue())){copy(in,zip);}zip.closeEntry();}
                JSONObject stages=edits.optJSONObject("stages");if(stages!=null)for(Iterator<String> it=stages.keys();it.hasNext();){String key=it.next();File image=stageImageFile(Integer.parseInt(key));if(image.isFile()){zip.putNextEntry(new ZipEntry("stages/"+key+".png"));try(InputStream in=new FileInputStream(image)){copy(in,zip);}zip.closeEntry();}}
                zipEntry(zip,"atelier-android.json",pack.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            lastConfigurationExport=doc;String saved=doc.toString();diagnostics.record("INFO","config","导出配置，资源数 "+manifest.length(),null);runOnUiThread(()->{busy=false;new AlertDialog.Builder(this).setTitle("配置已导出").setMessage(saved).setPositiveButton("确定",null).show();});
        }catch(Exception e){if(doc!=null)try{discardExport(doc);}catch(Exception ignored){}runOnUiThread(()->{busy=false;error(e);});}});
    }
    private void rebuildImportedStage(String name,JSONObject recipe,ZipFile zip,Map<Integer,File> cachedFaces,File target)throws Exception{
        java.util.regex.Matcher match=java.util.regex.Pattern.compile("Scenes/BGb([0-9]+)(?:_FullBake)?_Reduction").matcher(name);if(!match.matches())throw new IOException("背景资源名称无效");int stage=Integer.parseInt(match.group(1)),size=recipe.optInt("size",1024);boolean compatible=recipe.optBoolean("compatible",false);if(size!=1024&&size!=2048)throw new IOException("背景分辨率无效");if(compatible&&size==2048&&Runtime.getRuntime().maxMemory()<512L*1024*1024)throw new IOException("当前设备请使用 1024 兼容分辨率重新生成背景");
        File faceFile=cachedFaces.get(stage);if(faceFile==null){byte[] png=zipBytes(zip,"stages/"+stage+".png",16*1024*1024);android.graphics.Bitmap image=android.graphics.BitmapFactory.decodeByteArray(png,0,png.length);if(image==null||(long)image.getWidth()*image.getHeight()>8*1024*1024)throw new IOException("背景配方图像无效");byte[] faces;
            try{float[] basis;if(stage==101)basis=new float[]{1,0,0,0,0,-1,0,1,0};else{String camera=String.format(Locale.ROOT,"Work/FieldTest/BattleViewCameraSetting/BattleView_BGb%05d",stage);byte[] raw=originalResource(camera);TextureBundle.crypt(raw,assetKey(),assets.get(camera).seed);basis=new StageResources(raw).cameraBasis(stage);}int[] pixels=new int[image.getWidth()*image.getHeight()];image.getPixels(pixels,0,image.getWidth(),0,0,image.getWidth(),image.getHeight());BackgroundImage.whiten(pixels,recipe.optDouble("white",0));System.loadLibrary("atelier_voice");faces=StageResources.generateFaces(pixels,image.getWidth(),image.getHeight(),basis,size,compatible);}finally{image.recycle();}
            faceFile=File.createTempFile("imported-faces-",".bin",getCacheDir());cachedFaces.put(stage,faceFile);java.nio.file.Files.write(faceFile.toPath(),faces);
        }
        float exposure=(float)recipe.optDouble("exposure",0);if(!Float.isFinite(exposure)||Math.abs(exposure)>5)throw new IOException("背景曝光参数无效");Asset asset=assets.get(name);byte[] source=originalResource(name);TextureBundle.crypt(source,assetKey(),asset.seed);try(OutputStream out=encryptedOutput(target,asset.seed)){new StageResources(source).rebuildTo(skyShader(),java.nio.file.Files.readAllBytes(faceFile.toPath()),size,compatible,stage,exposure,recipe.optBoolean("neutral",false),out);}
    }
    private void importAndroidConfiguration(ZipFile zip)throws Exception{
        JSONObject pack=new JSONObject(zipText(zip,"atelier-android.json",8*1024*1024));if(pack.optInt("schema")!=1||!pack.optString("format").equals("atelier-android"))throw new IOException("不支持的安卓配置版本");
        JSONObject edits=pack.getJSONObject("edits");org.json.JSONArray entries=pack.getJSONArray("resources");if(entries.length()>10000)throw new IOException("配置资源过多");
        CardBackups backups=cardBackups();Asset main=assets.get("Master/mastermemory.bytes");byte[] current=readAsset(main);MasterTable next=new MasterTable(current),original=new MasterTable(backups.contains(main.hash)?backups.read(main.hash):current);EditJournal.replay(edits,next,original);
        Map<String,File> prepared=new LinkedHashMap<>();Map<String,Long> owners=new HashMap<>();Map<Integer,File> cachedFaces=new HashMap<>();File payload=null;long total=0;
        Map<String,byte[]> homeAudio=new HashMap<>();JSONObject homeRecipes=edits.optJSONObject("homes");if(homeRecipes!=null)for(Iterator<String> it=homeRecipes.keys();it.hasNext();){String id=it.next();prepareHomeAudio(homeAudio,Long.parseLong(id),Long.parseLong(homeRecipes.getString(id)),false,backups);}
        try{
            for(int i=0;i<entries.length();i++){
                JSONObject row=entries.getJSONObject(i);String name=row.getString("name");Asset target=assets.get(name);if(target==null||name.equals("Master/mastermemory.bytes"))throw new IOException("当前游戏缺少配置资源："+name);if(prepared.containsKey(name))throw new IOException("配置资源重复："+name);
                if(name.startsWith("Scenes/BGb")){java.util.regex.Matcher stage=java.util.regex.Pattern.compile("Scenes/BGb([0-9]+)(?:_FullBake)?_Reduction").matcher(name);JSONObject stages=edits.optJSONObject("stages");if(stage.matches()&&stages!=null){String id=Integer.toString(Integer.parseInt(stage.group(1)));JSONObject recipe=stages.optJSONObject(id);if(recipe!=null&&zip.getEntry("stages/"+id+".png")!=null){ZipEntry stored=zip.getEntry(row.getString("file"));if(stored==null||stored.getSize()<0||stored.getSize()>192L*1024*1024)throw new IOException("背景配置资源大小无效");total+=stored.getSize();if(total>2L*1024*1024*1024)throw new IOException("配置包过大");try(InputStream in=zip.getInputStream(stored)){if(!digestStream(in,192L*1024*1024).equals(row.getString("sha256")))throw new IOException("背景资源校验失败");}File file=File.createTempFile("config-scene-",".dat",getCacheDir());prepared.put(name,file);owners.put(name,Long.parseLong(row.getString("owner")));rebuildImportedStage(name,recipe,zip,cachedFaces,file);continue;}}}
                byte[] bytes=zipBytes(zip,row.getString("file"),192*1024*1024);total+=bytes.length;if(total>2L*1024*1024*1024)throw new IOException("配置包过大");if(!digest(bytes).equals(row.getString("sha256")))throw new IOException("配置资源校验失败："+name);
                if(!name.startsWith("sound/")){TextureBundle.crypt(bytes,assetKey(),Long.parseLong(row.getString("seed")));new BundleArchive(bytes);TextureBundle.crypt(bytes,assetKey(),target.seed);}
                if(name.startsWith("sound/")&&row.has("media")){VoiceBank source=new VoiceBank(bytes);byte[] currentBank=readAsset(target);org.json.JSONArray media=row.getJSONArray("media");for(int m=0;m<media.length();m++){long id=Long.parseLong(media.getString(m));int from=-1,to=-1;VoiceBank destination=new VoiceBank(currentBank);for(int n=0;n<source.clips.size();n++)if(source.clips.get(n).id==id)from=n;for(int n=0;n<destination.clips.size();n++)if(destination.clips.get(n).id==id)to=n;if(from<0||to<0)throw new IOException("当前语音包缺少音轨 "+id+"，未写入游戏");currentBank=destination.replace(to,source.clip(from));}bytes=currentBank;}
                if(homeAudio.containsKey(name))bytes=homeAudio.get(name);
                if(name.startsWith("Prefabs/UI/HomeIllustration/hi_")){String id=name.substring(name.lastIndexOf('_')+1);JSONObject homes=edits.optJSONObject("homes");if(homes!=null&&homes.has(id))bytes=HomeResources.replacement(homeSource(),Long.parseLong(id),Long.parseLong(homes.getString(id)));}
                File file=File.createTempFile("config-resource-",".dat",getCacheDir());prepared.put(name,file);owners.put(name,Long.parseLong(row.getString("owner")));java.nio.file.Files.write(file.toPath(),bytes);
            }
            if(next.labelsEdited()||next.fieldsEdited()){File file=File.createTempFile("config-master-",".dat",getCacheDir());prepared.put(main.path,file);owners.put(main.path,0L);java.nio.file.Files.write(file.toPath(),next.encode());}
            if(prepared.isEmpty())throw new IOException("配置包没有可应用的更改");
            String directory=prefs().getString("backup",prefs().getString("output",""));if(directory.isEmpty())directory="file:///storage/emulated/0/Download/影之工坊";Uri backup=createZip(Uri.parse(directory),"影之工坊-配置导入备份-"+System.currentTimeMillis()+".zip");
            try(ZipOutputStream out=new ZipOutputStream(exportOutput(backup))){for(String name:prepared.keySet()){Asset asset=assets.get(name);if(!backups.contains(asset.hash))backups.capture(asset.hash,readAsset(asset));zipEntry(out,"dat/"+asset.hash.substring(0,2)+"/"+asset.hash,backups.read(asset.hash));}}
            backups.capture(main.hash,current);Map<Long,Set<String>> backupOwners=new LinkedHashMap<>();for(String name:prepared.keySet()){long owner=owners.getOrDefault(name,0L);Set<String> hashes=backupOwners.computeIfAbsent(owner,k->new LinkedHashSet<>());hashes.add(assets.get(name).hash);if(owner>0)hashes.add(main.hash);}JSONObject savedNames=edits.optJSONObject("names");if(savedNames!=null)for(Iterator<String> it=savedNames.keys();it.hasNext();){long owner=Long.parseLong(it.next());backupOwners.computeIfAbsent(owner,k->new LinkedHashSet<>()).add(main.hash);}backups.record(backupOwners);
            payload=File.createTempFile("config-apply-",".zip",getCacheDir());try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(payload))){for(Map.Entry<String,File> e:prepared.entrySet()){Asset asset=assets.get(e.getKey());out.putNextEntry(new ZipEntry("dat/"+asset.hash.substring(0,2)+"/"+asset.hash));try(InputStream in=new FileInputStream(e.getValue())){copy(in,out);}out.closeEntry();}}
            applyGameZip(Uri.fromFile(payload));List<String> written=new ArrayList<>();for(String name:prepared.keySet())written.add(assets.get(name).hash);invalidateTextures(written);AppliedResources saved=new AppliedResources(channelFiles());for(Map.Entry<String,File> e:prepared.entrySet())if(!e.getKey().equals(main.path))recordApplied(saved,e.getKey(),assets.get(e.getKey()).seed,owners.get(e.getKey()),new FileInputStream(e.getValue()));
            JSONObject journal=editJournal().read();for(String section:new String[]{"names","fields","homes","stages"}){JSONObject incoming=edits.optJSONObject(section);if(incoming==null)continue;JSONObject sectionData=journal.optJSONObject(section);if(sectionData==null){sectionData=new JSONObject();journal.put(section,sectionData);}for(Iterator<String> it=incoming.keys();it.hasNext();){String key=it.next();sectionData.put(key,incoming.get(key));}}
            editJournal().write(journal);JSONObject stages=edits.optJSONObject("stages");if(stages!=null)for(Iterator<String> it=stages.keys();it.hasNext();){String id=it.next();String file="stages/"+id+".png";if(zip.getEntry(file)!=null)java.nio.file.Files.write(stageImageFile(Integer.parseInt(id)).toPath(),zipBytes(zip,file,16*1024*1024));}
            MasterTable updated=new MasterTable(next.encode());runOnUiThread(()->{master=updated;refreshAppliedOwners();busy=false;dirty=false;for(File f:staged.values())f.delete();staged.clear();changed.clear();updateControls();new AlertDialog.Builder(this).setTitle("已导入并写入游戏").setMessage("配置已按当前资源索引应用，重启游戏查看。原件已备份。").setPositiveButton("确定",null).show();});
        }finally{if(payload!=null)payload.delete();for(File file:prepared.values())file.delete();for(File file:cachedFaces.values())file.delete();}
    }

    private void exportDiagnostics(){
        if(busy)return;
        EditText description=new EditText(this);description.setHint("可填写症状、期望结果和重现步骤（选填）");description.setMinLines(3);
        LinearLayout panel=stack();panel.setPadding(dp(20),0,dp(20),0);panel.addView(text("导出最近 7 天的操作与错误堆栈、设备与运行环境。日志上限 3 MB，敏感字段会脱敏；不含游戏资源、图片和语音。文件仅保存到本机，不自动上传。",15));panel.addView(description);
        new AlertDialog.Builder(this).setTitle("导出错误日志").setView(panel).setNegativeButton("取消",null).setPositiveButton("导出 ZIP",(d,w)->{
            diagnosticDescription=description.getText().toString();
            String stamp=new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",Locale.ROOT).format(new Date());
            Intent save=new Intent(Intent.ACTION_CREATE_DOCUMENT);save.addCategory(Intent.CATEGORY_OPENABLE);save.setType("application/zip");save.putExtra(Intent.EXTRA_TITLE,"影之工坊-v1.1.1-"+stamp+"-"+diagnostics.session+".zip");
            try{startActivityForResult(save,DIAGNOSTICS);}catch(Exception e){error(e);}
        }).show();
    }
    private void writeDiagnostics(Uri doc,String description){
        if(busy)return;busy=true;
        worker.execute(()->{try{
            JSONObject state=new JSONObject().put("connected",master!=null).put("shizuku_connected",gameReader!=null&&gameReader.isBinderAlive()).put("draft_resources",staged.size()).put("screen",screen).put("dirty",dirty);
            OutputStream output=getContentResolver().openOutputStream(doc,"w");if(output==null)throw new IOException("无法打开日志保存位置");
            diagnostics.export(output,description,state);
            runOnUiThread(()->{busy=false;new AlertDialog.Builder(this).setTitle("日志已导出").setMessage(doc.toString()).setPositiveButton("确定",null).show();});
        }catch(Exception e){runOnUiThread(()->{busy=false;error(e);});}});
    }
    private void recoverMaster(){
        if(busy||master==null)return;
        if(dirty){error(new IOException("请先写入或还原未完成的草稿"));return;}
        new AlertDialog.Builder(this).setTitle("恢复更新后的文本与取景").setMessage("将已保存的自定义卡名、战场取景和主界面点击字幕重新应用到当前游戏数据，不覆盖官方新增卡牌。请先关闭游戏。").setNegativeButton("取消",null).setPositiveButton("恢复",(d,w)->{
            busy=true;worker.execute(()->{File payload=null;try{
                CardBackups backups=cardBackups();Asset asset=assets.get("Master/mastermemory.bytes");byte[] bytes=readAsset(asset);MasterTable next=new MasterTable(bytes),original=new MasterTable(backups.contains(asset.hash)?backups.read(asset.hash):bytes);
                int count=editJournal().replay(next,original);if(count==0)throw new IOException("没有已保存的文本或取景更改");
                backups.capture(asset.hash,bytes);payload=File.createTempFile("master-recover-",".zip",getCacheDir());
                try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(payload))){zipEntry(zip,"dat/"+asset.hash.substring(0,2)+"/"+asset.hash,next.encode());}
                applyGameZip(Uri.fromFile(payload));MasterTable updated=new MasterTable(next.encode());
                diagnostics.record("INFO","recover","恢复 "+count+" 项文本与取景",null);runOnUiThread(()->{master=updated;busy=false;new AlertDialog.Builder(this).setTitle("恢复完成").setMessage("已恢复 "+count+" 项更改，重启游戏查看。").setPositiveButton("确定",null).show();});
            }catch(Exception e){runOnUiThread(()->{busy=false;error(e);});}finally{if(payload!=null)payload.delete();}});
        }).show();
    }

    private void error(Exception e){
        String id=diagnostics==null?"":diagnostics.record("ERROR","operation",e.getMessage(),e);
        new AlertDialog.Builder(this).setTitle("操作未完成").setMessage(String.valueOf(e.getMessage())+"\n错误编号 "+id).setPositiveButton("确定",null).setNeutralButton("导出错误日志",(d,w)->exportDiagnostics()).show();
    }
}

