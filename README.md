# 轻云图库介绍

功能：通过路由器把手机相册备份到电脑，并且在本地图片删除后，能够继续像本地一样访问备份相册的软件

## 为什么要要做这款软件：

1. 现有网盘数据借用服务商的网络链路和存储

   （1）需要为传输速度和流量付费

   （2）有存储空间限制

   （3）数据传输会发生字节变化，数据不再原始纯粹

   （4）网盘数据泄露、数据丢失的事例比比皆是

2. 这款软件优点

   （1）网速由你自己决定（仅和路由器带宽有关），不需要任何流量

   （2）存储由自己掌控，且可并行存储

   （3）数据上传下载数据不会发生任何更改

   （4）大批量人员的数据可能会被偷窃，但不会有人跑到你家偷你的数据，没有人比你自己更在乎自己的数据

## 怎么使用：

1. 运行环境：Node.js 24 或更高

2. 启用后端服务器

   打开后端代码backEnd文件，在路径输入cmd，回车打开终端

   ![资源管理器地址栏中的 backEnd 路径](image_back/document/说明.assets/image1.png)

   ![在资源管理器地址栏输入 cmd](image_back/document/说明.assets/image2.png)

   （1）第一次启动：分别执行

   ```bash
   npm install
   npm run build
   npm start
   ```

   第一次启动会出现激活码，复制XXXX-XXXX-XXXX

   ```text
   ImageBack backend 1.0.0 (API v1) is listening on http://127.0.0.1:8787
   === ADMIN SETUP CODE (one-time; shown only on console) ===
       XXXX-XXXX-XXXX
   ==========================================================
   ```

   （2）后续启动只需要执行

   `npm start`

3. 打开后端控制页面[http://127.0.0.1:8787/admin](http://127.0.0.1:8787/admin)

   第一次进入需要输入激活码并且设置服务端密码，后续仅输入密码

   把监听端口重置一下，其他默认即可

   ![后端控制页面的服务器与存储设置](image_back/document/说明.assets/image3.png)

4. 配置备份地址，并行备份，就是添加多个存储地址，把相同的数据在不同磁盘分别备份一次，防止数据丢失

   ![后端控制页面的备份目录设置](image_back/document/说明.assets/image4.png)

5. 激活手机app

   （1）首先后端创建令牌，复制激活码

   ![后端控制页面的客户端访问令牌](image_back/document/说明.assets/image5.png)

   （2）打开任务管理器查看电脑端wifi的ip

   ![任务管理器中的 Wi-Fi 与 IPv4 地址](image_back/document/说明.assets/image6.png)

   （3）输入ip，激活码，验证并保存（注意手机电脑连接同一个wifi）

   <img src="image_back/document/说明.assets/image7.jpeg" alt="手机 App 的服务器连接设置" style="zoom:25%;" />

6. 旧文件补齐（针对添加了新的备份目录）

   配置新目录后打开旧文件补齐，并设置补齐时间，时间到了之后会把数据备份到新目录。备份完成之后失效，下一次需重新设置。

   <img src="image_back/document/说明.assets/image8.jpeg" alt="手机 App 的旧文件补齐设置" style="zoom: 25%;" />

7. 备份数据可以通过选择，也可以通过按数量备份（依照数据创建时间从前往后一次备份），第一次会对整个图集进行目录扫描，数据越多速度越慢，请耐心等待。
