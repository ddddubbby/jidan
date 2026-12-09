# 本地启动指南（无 Docker）

本分支（`feat-no-docker`）去掉了 Docker：MySQL、后端、Web 都直接装在本机（宿主机）上运行，原来指向 Docker 内部网络的地址全部改为本机地址。
**带 Docker 的版本原样保留在 `main` 分支**，要回去见第 9 节。

验证级别：多租户改造后（看板 MT-7），第 2 节的建库、建账号与第 4 节的连库测试在 macOS 上的 MySQL 8.0 跑过，后端测试 143 个全过。更早一轮在 Linux 沙箱里跑过本文其余命令（JDK 17.0.21、Node 22、nginx 1.24、模拟好生意、演示数据），后端、Web、nginx 转发、APK 版本接口、备份都能用。那一轮用的是 `mysql:8.4` 镜像，记下的“195 个测试全过”已过时，现在不能用 8.4（第 1 节）。Windows、macOS 上的安装步骤未在实机走过；真秤、真打印机、真实好生意账套未经实物验证。

---

## 1 需要装的东西

| 软件 | 版本 | 用途 |
|---|---|---|
| MySQL | **8.0** | 数据库。不能用 8.4：建表脚本 `V1__init.sql` 的 `weigh_record` 表有一列叫 `manual`，MySQL 8.4 把它当保留字，后端第一次启动建表就报 `ERROR 1064`（8.4.10 实测；8.0.46 上 V1 至 V8 都能执行） |
| JDK | **17** | 编译与运行后端（`backend/pom.xml` 里 `java.version` 已改为 17） |
| Node.js | 22 | 构建 Web 管理端、开发时跑 Vite |
| nginx | 任意近期版本 | 只在“部署模式”需要：提供 Web 静态文件、把 `/api` 转给后端、托管 APK。开发模式不需要 |
| Android SDK | 见 `README.md` 1.2 | 只在打 APP 时需要，与 Docker 无关，不变 |

参考装法（按自己的系统选一种）：

- **Ubuntu / Debian**：先 `apt-cache policy mysql-server` 看版本。是 8.0（Ubuntu 22.04、24.04 自带的就是）时 `sudo apt install mysql-server`；不是 8.0 时改用 MySQL 官方 APT 源，装时选 “mysql-8.0”。`sudo apt install openjdk-17-jdk nginx`；Node 22 用 NodeSource 或 nvm。
- **macOS**：`brew install mysql@8.0 openjdk@17 node@22 nginx`，按 brew 的提示把 `openjdk@17`、`mysql@8.0` 加进 PATH；`brew services start mysql@8.0`。brew 装不了 `mysql@8.0` 时，用 MySQL 官网 8.0 的 macOS 安装包。
- **Windows**：MySQL 官网 8.0 的 Windows 安装包（装成服务、端口 3306，步骤见 `doc/Windows启动后端.md` 第 2 节）；JDK 17 用 Eclipse Temurin 17 安装包；Node 22 安装包。命令在 Git Bash 里执行（`deploy/*.sh` 是 bash 脚本）。部署模式下的 nginx 可用 Windows 版 nginx。

装好后确认：

```
java -version        # 要显示 17
mysql --version      # 要显示 8.0.x
node -v              # v22.x
```

本机同时装了多个 JDK 时，跑后端前先指定：`export JAVA_HOME=<JDK 17 目录>`，`export PATH=$JAVA_HOME/bin:$PATH`。

---

## 2 建库与账号（只做一次）

建议在 MySQL 配置文件（Linux 一般是 `/etc/mysql/mysql.conf.d/mysqld.cnf` 或 `/etc/my.cnf`，Windows 是 `my.ini`）的 `[mysqld]` 段加上下面几行后重启 MySQL。与原来 Docker 里的 MySQL 启动参数一致：

```
[mysqld]
character-set-server=utf8mb4
collation-server=utf8mb4_0900_ai_ci
# 只给本机用，不对外开放 3306
bind-address=127.0.0.1
```

用 root 登录（`mysql -uroot -p`），执行：

```sql
-- 业务库与后端用的账号；密码与 deploy/.env 里的 EGG_DB_PASSWORD 一致
CREATE DATABASE IF NOT EXISTS egg CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER IF NOT EXISTS 'egg'@'localhost' IDENTIFIED BY 'egg';
CREATE USER IF NOT EXISTS 'egg'@'127.0.0.1' IDENTIFIED BY 'egg';
GRANT ALL ON egg.* TO 'egg'@'localhost';
GRANT ALL ON egg.* TO 'egg'@'127.0.0.1';

-- 只有跑后端的连库测试才需要（第 4 节）：测试临时建 eggtest_ 开头的库，测完删掉，所以要能建库、删库；
-- 不给它 egg 库的权限。eggtest_base 是 EGG_TEST_DB_URL 里写的库，测试只读它的行数，空库就行
CREATE USER IF NOT EXISTS 'egg_test'@'localhost' IDENTIFIED BY 'egg_test';
CREATE USER IF NOT EXISTS 'egg_test'@'127.0.0.1' IDENTIFIED BY 'egg_test';
GRANT ALL ON `eggtest\_%`.* TO 'egg_test'@'localhost';
GRANT ALL ON `eggtest\_%`.* TO 'egg_test'@'127.0.0.1';
CREATE DATABASE IF NOT EXISTS eggtest_base CHARACTER SET utf8mb4;
```

上面的 `egg`/`egg` 是开发用的账号密码。`backend/src/main/resources/application.yml` 里的默认账号不是它，开发模式要在命令里写明（第 4 节）。正式部署把密码换掉，并同步写进 `deploy/.env`。
表不用手建：后端第一次启动时由 Flyway 自动建好 19 张表（另有 Flyway 自己的 `flyway_schema_history`）。

---

## 3 配置（`deploy/.env`）

```
cp deploy/.env.example deploy/.env
```

打开 `deploy/.env`，数据库相关几项要与第 2 节建的一致：

| 项 | 默认 | 说明 |
|---|---|---|
| `EGG_DB_HOST` | `127.0.0.1` | 本机 MySQL。原来是 Docker 内部的 `mysql` 主机名 |
| `EGG_DB_PORT` | `3306` | |
| `EGG_DB_NAME` | `egg` | |
| `EGG_DB_USER` / `EGG_DB_PASSWORD` | `egg` / `change-me-db` | 改成第 2 节建的账号密码 |
| `EGG_DB_ROOT_PASSWORD` | `change-me-root` | 只有 `deploy/backup.sh` 用 |
| `EGG_PORT` | `8080` | 后端端口 |

其余各项（演示数据、初始管理员、初始平台管理员、好生意）的说明都写在 `.env.example` 里。初始管理员 `EGG_ADMIN_*` 只管 1 号公司“默认公司”；初始平台管理员 `EGG_PLATFORM_*` 用来登录平台后台（`/platform/login`），开通、停用别的公司。
`deploy/.env` 不入库，里面的密码不要提交。

---

## 4 开发模式（改代码时用）

三个终端，分别：

```
# 1) 后端：连本机 3306 的 egg 库，监听 8001。库账号写明第 2 节建的 egg/egg（application.yml 的默认账号不是它）。
#    application.yml 默认连真实好生意、不写演示数据；开发时用模拟好生意与演示数据
cd backend && EGG_DB_USER=egg EGG_DB_PASSWORD=egg EGG_SEED_DEMO=true CHANJET_MODE=fake ./mvnw spring-boot:run

# 2) Web：Vite 开发服务器，/api 自动转到 http://localhost:8001
cd web && npm ci && npm run dev
```

浏览器打开 `http://localhost:5173`，用演示账号登录（管理员 王会计 `13900002222` / `admin-demo-1234`；第二家公司的管理员 赵会计 `13900004444`，密码相同）。平台后台在 `http://localhost:5173/platform/login`（演示平台管理员 `13900009999` / `platform-demo-1234`）。各演示账号见 `deploy/.env.example`。

- 开发模式不读 `deploy/.env`；要改库地址或账号，用环境变量覆盖，例如 `EGG_DB_URL='jdbc:mysql://127.0.0.1:3307/egg?characterEncoding=utf8&connectionTimeZone=Asia/Shanghai' EGG_DB_USER=egg EGG_DB_PASSWORD=xxx ./mvnw spring-boot:run`。
- 后端不在本机 8001 时，Web 用 `API_TARGET=http://<地址>:<端口> npm run dev`。
- 真手机连开发机：APP 登录页“服务器”填 `http://<开发机局域网 IP>:8001`（直连后端）；安卓模拟器填 `http://10.0.2.2:8001`。

### 跑自动化测试

```
EGG_TEST_DB_URL='jdbc:mysql://127.0.0.1:3306/eggtest_base?user=egg_test&password=egg_test&characterEncoding=utf8&connectionTimeZone=Asia/Shanghai' make verify-backend
```

`make verify-backend` 就是 `cd backend && ./mvnw verify`。数据隔离、迁移、公司停用、演示数据等测试要连 MySQL，只在设了 `EGG_TEST_DB_URL` 时跑，没设就跳过，其余测试照跑。
设了时，测试借这个地址的服务器与账号（第 2 节建的 `egg_test`），每次新建一个 `eggtest_` 开头的随机名空库，在里面建表、写数据，JVM 退出时删掉；地址里的 `eggtest_base` 只读行数、核对没被改，不碰 `egg` 库。账号建不了库时，测试报“连库测试要在 EGG_TEST_DB_URL 的服务器上建库、删库，这个账号做不了”。
`make verify` 的 Web、APP 两步与 Docker 无关，不变。

---

## 5 部署模式（给手机和会计用）

```
# 1) 后端：读 deploy/.env，用 JDK 17 运行（还没打包时自动打一次），监听 127.0.0.1:8080
deploy/run-backend.sh

# 2) Web：打包成静态文件 web/dist
cd web && npm ci && npm run build

# 3) 站点：nginx 提供 web/dist，把 /api 转给 127.0.0.1:8080，托管 deploy/apk/
#    先把 deploy/nginx.conf 里的 /opt/egg 换成仓库在本机的实际目录，再放进 nginx 的配置目录
sudo cp deploy/nginx.conf /etc/nginx/conf.d/egg.conf
sudo nginx -t && sudo systemctl reload nginx

# 4) 检查
curl http://localhost/api/health        # {"status":"UP","db":"UP"}
```

浏览器打开 `http://<本机地址>`，平台后台在 `http://<本机地址>/platform/login`；手机 APP 登录页“服务器”填 `http://<本机局域网 IP>`（nginx 默认 80 端口，可省略）。
后端只跑一个进程：几处会与别家公司互锁的写操作在进程内排队，同一个库起两个后端进程时会失效（开发规格附录 C 第 32 条）。
nginx 的运行账号要能读到 `web/dist` 与 `deploy/apk/`；仓库放在家目录下时，注意家目录的权限，或者把仓库放到 `/opt/egg`。
Ubuntu 自带的 `/etc/nginx/sites-enabled/default` 也监听 80，和本站冲突时把它删掉。

**用 Tomcat 托管 Web（不用 nginx 时）**：把 `web/dist` 里的全部内容（含 `WEB-INF/`）放进 Tomcat 的 `webapps/ROOT/`，替换原有内容后重启 Tomcat。
必须放在 `ROOT`：页面和资源都按站点根路径 `/` 引用，放在 `webapps/egg/` 这类子目录下会打不开。
`WEB-INF/web.xml` 来自 `web/public/`，打包时自动带上；它让 Tomcat 在找不到文件时回 `index.html`，刷新 `/orders/10` 这类地址才不报 404。
这类回退响应的状态码仍是 404，浏览器照常显示页面，开发者工具的网络面板里会看到 404，属正常。
Tomcat 不转发 `/api`：打包前设 `VITE_API_BASE` 为后端地址（如 `VITE_API_BASE=http://<服务器地址>:8001 npm run build`），并把 Web 的地址加进后端允许的来源（`application.yml` 的 `egg.web-origins`，环境变量 `EGG_WEB_ORIGINS`）。
验证级别：只用内嵌 Tomcat 10.1 托管 `web/dist` 试过，现场 Tomcat 未经部署验证。

**后端常驻（可选）**：`deploy/run-backend.sh` 是前台运行，关掉终端就停了。要开机自启、挂了自动拉起，用 systemd：

```
sudo cp deploy/egg-backend.service.example /etc/systemd/system/egg-backend.service
# 改里面的 /opt/egg 与 User
sudo systemctl daemon-reload && sudo systemctl enable --now egg-backend
journalctl -u egg-backend -n 50 --no-pager     # 看日志
```

**发布 APP 新版本**、**备份**：与原来相同，`deploy/publish-apk.sh <apk>`、`deploy/backup.sh`。备份现在用本机的 `mysqldump`（装 MySQL 时带的客户端工具），读 `deploy/.env` 里的库名与 root 密码；每日定时见 `deploy/backup.cron.example`，恢复命令见 `deploy/backup.sh` 开头。

---

## 6 地址改动清单（Docker 内部地址 → 本机）

| 位置 | 原来（Docker） | 现在（本机） |
|---|---|---|
| 后端连数据库 `EGG_DB_URL` | `jdbc:mysql://mysql:3306/egg…`（compose 服务名 `mysql`） | `jdbc:mysql://127.0.0.1:3306/egg…`，由 `deploy/run-backend.sh` 按 `.env` 的 `EGG_DB_HOST/PORT/NAME` 拼出 |
| nginx 转发 `/api` | `proxy_pass http://backend:8080`（compose 服务名 `backend`） | `proxy_pass http://127.0.0.1:8080` |
| nginx 静态文件 | 容器内 `/usr/share/nginx/html` | 仓库的 `web/dist`（`deploy/nginx.conf` 里写 `/opt/egg/web/dist`，按实际目录改） |
| nginx APK 目录 | 容器内 `/usr/share/nginx/apk`（挂载 `deploy/apk`） | 仓库的 `deploy/apk/` |
| 备份 | `docker compose exec mysql mysqldump …` | 本机 `mysqldump -h127.0.0.1 -uroot …` |
| 后端集成测试 | Testcontainers 起 `mysql:8.4` 容器 | `EGG_TEST_DB_URL` 指向的 MySQL 上临时建 `eggtest_*` 库；没设就跳过连库测试 |
| `application.yml`、`web/vite.config.ts`、APP | 本来就指向 `localhost` / 用户填写的地址 | 不变 |

删掉的文件：`deploy/compose.yml`、`deploy/compose.dev.yml`、`deploy/backend.Dockerfile`、`deploy/web.Dockerfile`；`backend/pom.xml` 去掉了三个 Testcontainers 依赖，`java.version` 由 21 改为 17。
新增的文件：`deploy/run-backend.sh`、`deploy/egg-backend.service.example`、本文。

---

## 7 原来的 Docker 命令怎么换

`README.md` 已按无 Docker 改写；《移交与适配指南》里仍是 Docker 的写法，照下表换：

| 原来 | 现在 |
|---|---|
| `docker compose -f deploy/compose.dev.yml up -d`（起开发库） | 本机 MySQL 8.0 服务启动着即可（`sudo systemctl start mysql` / `brew services start mysql@8.0` / Windows 服务） |
| `docker compose -f deploy/compose.yml up -d --build` | `deploy/run-backend.sh`（或 `systemctl restart egg-backend`）＋ `cd web && npm run build`，nginx 已配好时无需重启 |
| `docker compose -f deploy/compose.yml ps` | `curl http://localhost/api/health`；`systemctl status egg-backend mysql nginx` |
| `docker compose -f deploy/compose.yml logs backend` | 前台运行的终端；或 `journalctl -u egg-backend` |
| `docker compose -f deploy/compose.yml logs web` | `/var/log/nginx/access.log`、`error.log` |
| `docker compose … exec -T mysql sh -c 'MYSQL_PWD=… mysql -uroot … "$MYSQL_DATABASE" -e "…"'` | `mysql -h127.0.0.1 -uroot -p --default-character-set=utf8mb4 egg -e "…"` |
| `docker compose -f deploy/compose.yml stop web backend` / `start` | 停、启后端（Ctrl+C 后重跑 `deploy/run-backend.sh`，或 `systemctl stop/start egg-backend`） |
| `docker compose -f deploy/compose.yml down` | 停后端；数据一直在 MySQL 里 |
| `down -v`（删数据卷重建库） | `DROP DATABASE egg; CREATE DATABASE egg …;`（会丢数据，先备份） |
| 构建镜像时配代理 | 不再需要：Maven、npm 直接在本机跑，用本机的代理设置 |

---

## 8 常见问题

| 现象 | 先看 |
|---|---|
| 后端启动报 `Communications link failure` | MySQL 没启动，或 `.env` 里的主机、端口不对 |
| 报 `Access denied for user 'egg'` | `.env` 的 `EGG_DB_USER/PASSWORD` 与第 2 节建的不一致；或只建了 `'egg'@'localhost'`、没建 `'egg'@'127.0.0.1'` |
| 开发模式报 `Access denied for user`，引号里的用户名不是 `egg` | 命令里没写 `EGG_DB_USER=egg EGG_DB_PASSWORD=egg`，后端用了 `application.yml` 的默认账号（第 4 节） |
| 报 `Unsupported class file major version` 或 `release version 17 not supported` | 用的不是 JDK 17：`java -version`，按第 1 节设 `JAVA_HOME` |
| 连库测试报“这个账号做不了”（建库、删库） | 没按第 2 节给 `egg_test` 授 `eggtest\_%` 的权限，或 `EGG_TEST_DB_URL` 里的账号不对 |
| 连库测试全部跳过 | 没设 `EGG_TEST_DB_URL`（第 4 节） |
| 浏览器打开是 nginx 欢迎页 | 默认站点没删：删 `/etc/nginx/sites-enabled/default` 后 reload |
| 页面打开是 403/404 | `deploy/nginx.conf` 里的目录没改成实际目录，或 nginx 读不到 `web/dist`（权限） |
| Tomcat 上首页能开，刷新 `/orders/10` 这类地址报 404 | `webapps/ROOT/` 里少了 `WEB-INF/web.xml`（用的是旧包，或拷的时候漏了），或 `dist` 没放在 `ROOT` 下（第 5 节） |
| 页面能开、登录报网络错误 | 后端没起来：`curl http://127.0.0.1:8080/api/health` |
| 中文姓名乱码 | 运行后端的环境不是 UTF-8；`run-backend.sh` 已设 `LANG=C.UTF-8`，自己用 `java -jar` 起时也要设 |

---

## 9 回到 Docker 版

Docker 版没有删，就是 `main` 分支（本分支从它当时的状态拉出）：

```
git checkout main
docker compose -f deploy/compose.yml up -d --build
```

两边的数据不互通：Docker 版的数据在 Docker 数据卷里，本分支的数据在本机 MySQL 里。要把本机数据带回 Docker 版，先 `deploy/backup.sh` 导出，再按 `main` 上 `deploy/backup.sh` 开头写的恢复命令导入。
回 Docker 版前先停掉本机的后端和 nginx，或让它们换个端口，免得占着 80、8080（以及本机 MySQL 占着 3306 时，`compose.dev.yml` 的开发库要换 `EGG_DB_PORT`）。
