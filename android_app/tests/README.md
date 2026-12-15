# 闪卡异画映射回归

PremiumMappings.java 读取参数指定的本机解包主表，不附带游戏数据。使用 JDK 17，先编译 src/MasterTable.java 及其依赖，再以同一 classpath 编译并运行 com.atelier.android.PremiumMappings <master.bytes>。

覆盖全部藏馆随从异画，禁止其 premiumArt 被纹章/信仰或闪卡自身记录覆盖为普通卡图，固定检查莉迪耶尔与拉拉安瑟姆回归样例。当前 11.10.15 主表共 112 个条目。

MaterialRuntimeProbe.java 用解密后的生成材质包验证 Unity 实际加载所需的目录顺序和特效像素完整性，防止独立解析成功却在游戏中丢失贴图的回归。

## 官服与 B 服目录回归

`GameDirectoriesTest.java` 可与 `src/GameDirectories.java` 使用 JDK 17 直接编译运行。覆盖两渠道根目录、索引和 dat 读取白名单、写入根目录白名单、越界及相似包名拒绝，以及 B 服独立数据目录。无需游戏数据，不写游戏文件。

## 主界面依赖与内嵌语音回归

`HomeRegression.java` 使用本机私有样本目录，目录内 resources.tsv 每行是逻辑资源名、哈希、seed、依赖（tab 分隔），文件按哈希命名，另以第二个参数指定包体密钥文件；不随源码发布游戏样本。验证 1005→107541102/900005 的单 CAB 合并、内嵌与外置四条语音事件双向替换字节一致。可用 `-Xmx256m` 检查低堆内存；输出使用 UnityPy 独立核对所有本地引用、贴图像素流、PathID 排序及音频银行。
