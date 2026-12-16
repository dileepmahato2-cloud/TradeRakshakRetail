# TradeRakshak™ v11.5 — Installation Guide (No Docker Required)

## What's New in This Version
- **No Docker Desktop required** — runs directly with Java
- **No system Java install required** — portable JDK downloads automatically
- **No Node.js or Maven install required** — everything downloads automatically
- Stock Ranking Engine (11-parameter scoring)
- Support & Resistance widget (Sahi logic, 4 indices)

---

## Minimum Requirements
| Item | Requirement |
|------|------------|
| OS | Windows 10/11 (64-bit) |
| RAM | 4 GB (8 GB recommended) |
| Disk | 2 GB free space |
| Internet | Required for first-time setup only |

---

## Windows — First Time Installation

1. **Extract** the ZIP file to any folder (e.g. `E:\Share Market\TradeRakshak\`)
2. **Double-click** `INSTALL.bat`
3. The installer will:
   - Download Java 21 automatically (one-time, into this folder only)
   - Download and build the application (~80 MB, one-time)
   - Start the application automatically
4. **Wait** for "Started TradeRakshakApplication" message
5. **Open browser** at: **http://localhost:8080**

### Login
- Email: `superadmin@traderakshak.local`
- Password: your own. On a new database the first password is written to
  `data/FIRST-LOGIN.txt`; sign in, change it, then delete that file.
- Choose the card that fits the login: **Admin**, **Retail** or **Training Institute** (institutes,
  their facilitators and students). With the wrong card the login is refused.
- Email or username both work. Nobody is forced to change a password. Before other people can reach the
  site, change any sample password yourself: choose **Change password** on the Profile page.

### Keep `data/keys` with your backups
Stored broker logins are encrypted with a key in `data/keys`, which is not part of the database
backup. Copy that folder once to a safe place. If it is lost, only the broker login has to be
entered again.

---

### Roles and permissions
Each login has a role, worked out from its user type and institute. The menu and the server both
follow the role.

1. **Before the first deploy of this version on a live server**, run `bash PREVIEW-ROLES.sh` in the
   application folder. It only reads, and lists every login with the role it will get.
2. After the deploy, sign in as the super admin and open **Access Control > Permissions**. A site
   already in use starts as *Watching only*: menus follow the roles, but the server only writes down
   what it would refuse.
3. After a day or two, look at **Refused requests** there. If nobody lost something they need,
   press **Start enforcing**. A new installation enforces from the start. Until you press it, a user
   who knows the server addresses can still read the pages meant for administrators.

### Training institutes
1. **Access Control > Institutes**: add the institute, set how many facilitators and students it may
   have, then press **Add manager**. The password is shown once.
2. The manager signs in with **Training Institute**, adds facilitators and students one by one or
   from a CSV or Excel file, and decides under **Mapping** who looks after whom.

### Two settings in `.env` you normally leave alone
- `API_DOCS=true` shows the list of all server addresses at `/api/swagger-ui.html`, without a login.
  For a developer's PC only.
- `FORWARD_HEADERS=none` if people reach the application directly and not through a web server such as
  nginx. Login Activity then shows the address of the connection itself.

## Day-to-Day Use (After First Install)

| Action | Windows |
|--------|---------|
| Start app | Double-click `START.bat` |
| Stop app | Double-click `STOP.bat` or Ctrl+C |
| Access | http://localhost:8080 |

**Starting takes 10–20 seconds** (not minutes — first install was the slow part).

---

## Linux / Mac

```bash
chmod +x install.sh
bash install.sh
```

Then start with `bash start.sh`.

---

## Data & Settings

| Item | Location |
|------|---------|
| Database | `data\app.db` |
| Uploaded files | `uploads\` |
| Exports | `exports\` |
| Settings | `.env` |
| Java (portable) | `jdk21\` |
| Built app | `backend\target\*.jar` |

**Your data is never sent anywhere.** Everything stays in this folder.

---

## Upgrade from Previous Version

Copy your `data\` folder and `.env` file to the new version folder, then run `INSTALL.bat`.  
Database migrations run automatically — no data loss.

---

## Troubleshooting

| Problem | Solution |
|---------|---------|
| "Java not found" | INSTALL.bat downloads it automatically |
| Build fails | Check internet, free up disk space, retry |
| Port 8080 busy | Edit `.env`, change `PORT=8081`, restart |
| App doesn't open | Wait 30 sec, try http://localhost:8080 manually |
| "Antivirus blocked" | Add the folder to antivirus exclusions |

---

## Technical Architecture

```
INSTALL.bat
    │
    ├── Downloads portable JDK 21 → jdk21\  (if not present)
    ├── Maven builds: Angular + Spring Boot → single JAR
    │       Angular static files → backend/src/main/resources/static/
    │       Spring Boot packages → backend/target/traderakshak-backend-11.5.0.jar
    │
    └── Starts: java -jar traderakshak-backend-11.5.0.jar
                    │
                    ├── Serves Angular frontend at  http://localhost:8080/
                    ├── Serves REST API at          http://localhost:8080/api/
                    ├── PostgreSQL database at      localhost:5432/traderakshak
                    └── Flyway auto-migrates DB on start
```

The single JAR contains everything: frontend, backend, and database driver.

---

## Database: environments, backups, recovery

- **[DATABASE-ENVIRONMENTS.md](DATABASE-ENVIRONMENTS.md)** — which database a run talks
  to, the environment variables that decide it, and how to switch between local and
  production without changing any code.
- **[DATABASE-RECOVERY.md](DATABASE-RECOVERY.md)** — the scheduled backup, how to prove
  a backup actually restores, step-by-step recovery, and the procedure for applying
  the schema to a production server.

Local PostgreSQL is for all development, testing and debugging. The server database
is for production only.

| Task | Command |
|---|---|
| Back up now | `BACKUP-DATABASE.bat` |
| Prove the newest backup restores | `VERIFY-BACKUP.bat` |
