# Deploying SignOff to Oracle Cloud (Always Free)

Target layout:

```mermaid
flowchart LR
    U[Browser] -- "HTTP :8080 (your IP only)" --> VM
    subgraph VM["Compute VM (Always Free, Ampere A1)"]
        APP[SignOff app] --> SUT[Order-to-cash SUT]
        APP --> TRI[Triage service]
    end
    APP -- "mTLS 1522 + wallet" --> ADB[(Autonomous Database<br/>Always Free)]
```

You do the console steps; this guide says exactly what to click and run. Everything here stays inside
the **Always Free** tier.

> **Cost note.** Oracle asks for a card when you sign up (identity check). Always Free resources are not
> charged. To stay safe: keep the account on the Free Tier (do not click "Upgrade to Pay As You Go"),
> make sure every resource you create shows the **Always Free** label, and add a budget alert
> (Billing & Cost Management > Budgets > Create budget, amount 1, alert at 100%).

---

## 1. Create the Autonomous Database

1. Console > **Oracle Database > Autonomous Database > Create Autonomous Database**.
2. Display name and database name: `signoff`.
3. Workload type: **Transaction Processing**. Deployment: **Serverless**.
4. Switch on **Always Free**. Database version: **23ai**.
5. Set the ADMIN password (store it in a password manager).
6. Network access: **Secure access from everywhere**. Leave **Require mutual TLS (mTLS) authentication** ticked.
7. Create, and wait until the status is **Available**.

## 2. Download the wallet

1. On the database page: **Database connection > Download wallet**, type **Instance wallet**.
2. Choose a wallet password and download `Wallet_signoff.zip`. Keep it out of git (`.gitignore` already
   ignores `wallet/` and `Wallet_*/`).
3. Note the TNS aliases in `tnsnames.ora` inside the zip: `signoff_high`, `signoff_medium`, `signoff_low`, ...
   The app uses `signoff_low` by default (set `ADB_TNS_ALIAS` to change it).

## 3. Create the application schema

The app should not run as ADMIN. On the database page open **Database actions > SQL** (signed in as ADMIN) and run,
with your own password:

```sql
CREATE USER signoff IDENTIFIED BY "Choose-A-Strong-Passw0rd";
GRANT CREATE SESSION, CREATE TABLE, CREATE VIEW, CREATE PROCEDURE,
      CREATE TRIGGER, CREATE SEQUENCE, CREATE JOB TO signoff;
ALTER USER signoff QUOTA UNLIMITED ON DATA;
```

`CREATE JOB` is needed by migration `V5__nightly_job.sql` (the DBMS_SCHEDULER job). Flyway creates
everything else when the app first starts.

## 4. Create the compute VM

1. Console > **Compute > Instances > Create instance**.
2. Image: **Canonical Ubuntu 24.04**. Shape: **Ampere VM.Standard.A1.Flex**, 2 OCPU and 12 GB memory
   (Always Free allows up to 4 OCPU / 24 GB in total). If A1 capacity is unavailable in your region, retry
   later or pick another availability domain.
3. Networking: **Create new virtual cloud network** and **public subnet**, **Assign a public IPv4 address**.
4. Add your SSH public key. Create.

## 5. Open the firewall for the app

Two layers must allow port 8080.

**Security list (VCN):** Networking > Virtual cloud networks > your VCN > Security Lists > Default Security List >
**Add Ingress Rules**:

| Source CIDR | Protocol | Destination port | Why |
|---|---|---|---|
| `<your public IP>/32` | TCP | 8080 | SignOff UI, only from your machine |
| (already there) `0.0.0.0/0` | TCP | 22 | SSH; narrow it to your IP too if you like |

The database needs no rule: the VM connects out to ADB on port 1522, which is allowed by default.

**Host firewall (Ubuntu images on OCI ship with iptables rules):** after SSH-ing in:

```bash
sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport 8080 -j ACCEPT
sudo netfilter-persistent save
```

## 6. Install Docker on the VM

```bash
ssh ubuntu@<vm-public-ip>
sudo apt-get update
sudo apt-get install -y docker.io docker-compose-v2 git unzip
sudo usermod -aG docker ubuntu
exit   # log in again so the docker group applies
```

## 7. Get the code and the wallet onto the VM

The repository is private, so clone it with a GitHub personal access token (read-only, this repo only)
or a deploy key:

```bash
ssh ubuntu@<vm-public-ip>
git clone https://github.com/RithvikReddy0-0/signoff.git
```

From your own machine, copy the wallet:

```powershell
scp Wallet_signoff.zip ubuntu@<vm-public-ip>:~/signoff/deploy/
```

On the VM:

```bash
cd ~/signoff/deploy
unzip Wallet_signoff.zip -d wallet
cat > .env <<'EOF'
DB_PASSWORD=Choose-A-Strong-Passw0rd
ADB_TNS_ALIAS=signoff_low
EOF
chmod 600 .env
```

`DB_PASSWORD` is the `signoff` user's password from step 3. LLM settings are optional; without a key the
app runs, it just cannot draft new tests.

## 8. Start it

```bash
cd ~/signoff
docker compose -f deploy/docker-compose.oci.yml --env-file deploy/.env up -d --build
docker compose -f deploy/docker-compose.oci.yml logs -f app   # wait for "Started EngineApplication"
```

Open `http://<vm-public-ip>:8080`. On first start Flyway creates the schema in ADB and the app loads the
requirements and the approved fixture tests.

## How the `oci` profile connects

`engine/src/main/resources/application-oci.yml`:

```yaml
url: jdbc:oracle:thin:@${ADB_TNS_ALIAS:signoff_low}?TNS_ADMIN=${TNS_ADMIN:/wallet}
```

- `TNS_ADMIN` points the Oracle JDBC driver at the unzipped wallet (mounted read-only at `/wallet`).
- The driver reads `tnsnames.ora` for the alias and `ojdbc.properties` for the wallet location, then opens
  a TLS connection with the client certificate in `cwallet.sso` (that is the "mutual" in mTLS).
- `oraclepki` on the classpath is what lets the driver read the `.sso` wallet.

## Housekeeping

- An Always Free ADB is stopped after 7 days without connections and deleted after 90 days stopped.
  Start it again from the console before a demo.
- To stop the app: `docker compose -f deploy/docker-compose.oci.yml down`.
- Rotate the `signoff` password with `ALTER USER signoff IDENTIFIED BY "...";` and update `deploy/.env`.
