# 院内 SPD 系统

基于《院内SPD系统产品需求文档》的初始工程骨架。

## 固定版本

当前发布版本固定为 **VL1.10**，npm、Maven 和默认部署镜像使用对应的标准版本 `1.10.0`。页面版本从`frontend/src/config/appVersion.ts` 读取，不根据日期、构建时间或启动次数递增。后续仅在明确发布新版本时手动调整；数据库迁移和业务单据版本独立管理。

## 端口

- 后端 Spring Boot：`1818`
- 前端 Vue3/Vite：`1820`

## 启动

```powershell
npm install
npm run dev:frontend
```

```powershell
npm run dev:backend
```

后端健康检查：`http://localhost:1818/api/health`

Windows 可通过桌面的“SPD 后端控制”快捷方式启动、重启、关闭或查看后端状态，也可使用命令：

```powershell
npm run backend:start
npm run backend:restart
npm run backend:stop
npm run backend:status
```

## 数据库

默认连接 MySQL：

- 数据库：`ISPD`
- 地址：`localhost:3306`
- 账号：`admin`
- 密码：`admin123`

初始化脚本：[01-create-ispd-database.sql](D:/SPD-PR/backend/src/main/resources/db/init/01-create-ispd-database.sql)

## 代码规范

- [SPD Code Standards](D:/SPD-PR/docs/code-standards.md)

## Docker 一键部署

Windows双击 `一键Docker部署.bat`；Linux运行 `sh deploy/start.sh`。全部运行依赖在容器内，离线镜像包使用 `deploy/package.ps1` 或 `sh deploy/package.sh` 导出。详见 [Docker部署说明](deploy/README.docker.md)。
