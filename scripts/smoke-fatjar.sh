#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C

repo_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
default_env_it_file="$repo_root/.env.it"

path_mode="all"
while [[ $# -gt 0 ]]; do
  case "$1" in
    --path)
      shift
      [[ $# -gt 0 ]] || { printf 'Missing value for --path (b2c|b2b2c|all)\n' >&2; exit 1; }
      path_mode="$1"
      shift
      ;;
    --path=*)
      path_mode="${1#--path=}"
      shift
      ;;
    *)
      printf 'Unknown argument: %s\n' "$1" >&2
      exit 1
      ;;
  esac
done

case "$path_mode" in
  b2c|b2b2c|all) ;;
  *)
    printf 'Unsupported --path value: %s (expected b2c, b2b2c, or all)\n' "$path_mode" >&2
    exit 1
    ;;
esac

for cmd in java curl jq python3; do
  command -v "$cmd" >/dev/null 2>&1 || { printf 'Missing required command: %s\n' "$cmd" >&2; exit 1; }
done

if [[ -n "${ENV_IT_FILE:-}" ]]; then
  if [[ -f "$ENV_IT_FILE" ]]; then
    set -a
    # shellcheck disable=SC1090
    source "$ENV_IT_FILE"
    set +a
  else
    printf 'Missing ENV_IT_FILE: %s\n' "$ENV_IT_FILE" >&2
    exit 1
  fi
elif [[ -f "$default_env_it_file" ]]; then
  set -a
  # shellcheck disable=SC1090
  source "$default_env_it_file"
  set +a
fi

mysql_host="${IT_MYSQL_HOST:?IT_MYSQL_HOST is required (export env vars directly, set ENV_IT_FILE, or copy .env.it.example to .env.it)}"
mysql_port="${IT_MYSQL_PORT:-3306}"
mysql_admin_user="${IT_MYSQL_ADMIN_USER:?IT_MYSQL_ADMIN_USER is required (export env vars directly, set ENV_IT_FILE, or copy .env.it.example to .env.it)}"
mysql_admin_password="${IT_MYSQL_ADMIN_PASSWORD:?IT_MYSQL_ADMIN_PASSWORD is required (export env vars directly, set ENV_IT_FILE, or copy .env.it.example to .env.it)}"
redis_url="${IT_REDIS_URL:?IT_REDIS_URL is required (export env vars directly, set ENV_IT_FILE, or copy .env.it.example to .env.it)}"

b2c_jar="$repo_root/backend/mall-app-b2c/target/mall-app-b2c-0.1.0-SNAPSHOT-all.jar"
b2b2c_jar="$repo_root/backend/mall-app-b2b2c/target/mall-app-b2b2c-0.1.0-SNAPSHOT-all.jar"

tmp_dir="$(mktemp -d)"
active_pid=""
created_dbs=()
created_prefixes=()

if ! command -v mysql >/dev/null 2>&1; then
  mysql_driver_jar="$(find "${MAVEN_REPO_LOCAL:-${HOME}/.m2/repository}/com/mysql/mysql-connector-j" -name "mysql-connector-j-*.jar" | sort -V | tail -n 1)"
  [[ -n "$mysql_driver_jar" && -f "$mysql_driver_jar" ]] || {
    printf 'Missing mysql CLI and mysql-connector-j jar in Maven repo\n' >&2
    exit 1
  }
  mkdir -p "$tmp_dir/mysql-shim/bin" "$tmp_dir/mysql-shim/classes"
  cat > "$tmp_dir/mysql-shim/JdbcMysqlCli.java" <<'EOF'
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.Properties;

public class JdbcMysqlCli {
    public static void main(String[] args) throws Exception {
        String host = "127.0.0.1";
        String port = "3306";
        String user = "root";
        String database = "";
        String execSql = null;
        String password = System.getenv("MYSQL_PWD");

        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.startsWith("--host=")) host = a.substring(7);
            else if (a.startsWith("--port=")) port = a.substring(7);
            else if (a.startsWith("--user=")) user = a.substring(7);
            else if (a.startsWith("--database=")) database = a.substring(11);
            else if (a.equals("-e") && i + 1 < args.length) execSql = args[++i];
            else if (a.startsWith("--execute=")) execSql = a.substring(10);
        }

        String url = "jdbc:mysql://" + host + ":" + port + "/" + (database == null ? "" : database)
                + "?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8";
        Properties props = new Properties();
        props.setProperty("user", user);
        if (password != null) props.setProperty("password", password);

        try (Connection conn = DriverManager.getConnection(url, props)) {
            if (execSql != null) {
                feedText(conn, execSql + ";");
            } else {
                BufferedReader br = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                StateParser parser = new StateParser(conn);
                String line;
                while ((line = br.readLine()) != null) {
                    parser.feed(line + "\n");
                }
                parser.flushRemaining();
            }
        }
    }

    private static void feedText(Connection conn, String sql) throws Exception {
        StateParser parser = new StateParser(conn);
        parser.feed(sql);
        parser.flushRemaining();
    }

    private static final class StateParser {
        private final Connection conn;
        private final StringBuilder buf = new StringBuilder();
        private boolean inSingle = false;
        private boolean inDouble = false;
        private boolean inBacktick = false;
        private boolean inLineComment = false;
        private boolean inBlockComment = false;
        private boolean escaped = false;

        StateParser(Connection conn) {
            this.conn = conn;
        }

        void feed(String chunk) throws Exception {
            for (int i = 0; i < chunk.length(); i++) {
                char c = chunk.charAt(i);
                char next = (i + 1 < chunk.length()) ? chunk.charAt(i + 1) : '\0';

                if (inLineComment) {
                    buf.append(c);
                    if (c == '\n') inLineComment = false;
                    continue;
                }
                if (inBlockComment) {
                    buf.append(c);
                    if (c == '*' && next == '/') {
                        buf.append('/');
                        i++;
                        inBlockComment = false;
                    }
                    continue;
                }
                if (inSingle) {
                    buf.append(c);
                    if (escaped) escaped = false;
                    else if (c == '\\') escaped = true;
                    else if (c == '\'') {
                        if (next == '\'') { buf.append(next); i++; }
                        else inSingle = false;
                    }
                    continue;
                }
                if (inDouble) {
                    buf.append(c);
                    if (escaped) escaped = false;
                    else if (c == '\\') escaped = true;
                    else if (c == '"') {
                        if (next == '"') { buf.append(next); i++; }
                        else inDouble = false;
                    }
                    continue;
                }
                if (inBacktick) {
                    buf.append(c);
                    if (c == '`') {
                        if (next == '`') { buf.append(next); i++; }
                        else inBacktick = false;
                    }
                    continue;
                }

                if (c == '-' && next == '-' && (i + 2 >= chunk.length() || Character.isWhitespace(chunk.charAt(i + 2)))) {
                    buf.append(c);
                    inLineComment = true;
                    continue;
                }
                if (c == '#') {
                    buf.append(c);
                    inLineComment = true;
                    continue;
                }
                if (c == '/' && next == '*') {
                    buf.append("/*");
                    i++;
                    inBlockComment = true;
                    continue;
                }
                if (c == '\'') {
                    buf.append(c);
                    inSingle = true;
                    continue;
                }
                if (c == '"') {
                    buf.append(c);
                    inDouble = true;
                    continue;
                }
                if (c == '`') {
                    buf.append(c);
                    inBacktick = true;
                    continue;
                }
                if (c == ';') {
                    executeStmt(buf.toString());
                    buf.setLength(0);
                    continue;
                }
                buf.append(c);
            }
        }

        void flushRemaining() throws Exception {
            executeStmt(buf.toString());
            buf.setLength(0);
        }

        private void executeStmt(String raw) throws Exception {
            String trimmed = stripCommentsAndTrim(raw);
            if (trimmed.isEmpty()) return;
            try (Statement st = conn.createStatement()) {
                boolean hasRs = st.execute(raw);
                while (true) {
                    if (hasRs) {
                        try (ResultSet rs = st.getResultSet()) {
                            ResultSetMetaData md = rs.getMetaData();
                            int cols = md.getColumnCount();
                            while (rs.next()) {
                                StringBuilder row = new StringBuilder();
                                for (int c = 1; c <= cols; c++) {
                                    if (c > 1) row.append('\t');
                                    String v = rs.getString(c);
                                    row.append(v == null ? "NULL" : v);
                                }
                                System.out.println(row);
                            }
                            System.out.flush();
                        }
                    } else if (st.getUpdateCount() == -1) {
                        break;
                    }
                    hasRs = st.getMoreResults();
                }
            }
        }

        private String stripCommentsAndTrim(String s) {
            StringBuilder out = new StringBuilder();
            boolean lc = false, bc = false;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                char next = (i + 1 < s.length()) ? s.charAt(i + 1) : '\0';
                if (lc) {
                    if (c == '\n') lc = false;
                    continue;
                }
                if (bc) {
                    if (c == '*' && next == '/') { i++; bc = false; }
                    continue;
                }
                if (c == '-' && next == '-') { lc = true; continue; }
                if (c == '#') { lc = true; continue; }
                if (c == '/' && next == '*') { i++; bc = true; continue; }
                if (!Character.isWhitespace(c)) out.append(c);
            }
            return out.toString();
        }
    }
}
EOF
  javac -d "$tmp_dir/mysql-shim/classes" "$tmp_dir/mysql-shim/JdbcMysqlCli.java"
  cat > "$tmp_dir/mysql-shim/bin/mysql" <<EOF
#!/usr/bin/env bash
exec java -cp "$tmp_dir/mysql-shim/classes:$mysql_driver_jar" JdbcMysqlCli "\$@"
EOF
  chmod +x "$tmp_dir/mysql-shim/bin/mysql"
  export PATH="$tmp_dir/mysql-shim/bin:$PATH"
fi

cleanup_redis_prefix() {
  local prefix="$1"
  python3 - "$redis_url" "$prefix" <<'PY' || true
import socket, sys
from urllib.parse import urlparse

uri = urlparse(sys.argv[1])
prefix = sys.argv[2]
host = uri.hostname or "127.0.0.1"
port = uri.port or 6379
password = uri.password
db = int((uri.path or "/0").lstrip("/") or "0")

def send_cmd(sock, *args):
    buf = f"*{len(args)}\r\n".encode()
    for a in args:
        b = a.encode() if isinstance(a, str) else a
        buf += f"${len(b)}\r\n".encode() + b + b"\r\n"
    sock.sendall(buf)

def read_line(f):
    line = f.readline()
    if not line:
        raise EOFError()
    return line[:-2]

def read_resp(f):
    prefix_byte = f.read(1)
    if not prefix_byte:
        raise EOFError()
    if prefix_byte in (b'+', b'-', b':'):
        val = read_line(f)
        if prefix_byte == b'-':
            raise RuntimeError(val.decode())
        return int(val) if prefix_byte == b':' else val.decode()
    if prefix_byte == b'$':
        n = int(read_line(f))
        if n == -1:
            return None
        data = f.read(n)
        f.read(2)
        return data.decode('utf-8', errors='replace')
    if prefix_byte == b'*':
        n = int(read_line(f))
        if n == -1:
            return None
        return [read_resp(f) for _ in range(n)]
    raise RuntimeError(f"Unknown RESP prefix {prefix_byte}")

with socket.create_connection((host, port), timeout=5) as s:
    f = s.makefile("rb")
    if password:
        send_cmd(s, "AUTH", password)
        read_resp(f)
    send_cmd(s, "SELECT", str(db))
    read_resp(f)
    for pattern in (prefix + "*", "mall:lock:*"):
        cursor = "0"
        while True:
            send_cmd(s, "SCAN", cursor, "MATCH", pattern, "COUNT", "200")
            res = read_resp(f)
            cursor, keys = res[0], res[1]
            if keys:
                send_cmd(s, "DEL", *keys)
                read_resp(f)
            if cursor == "0":
                break
PY
}

cleanup() {
  if [[ -n "$active_pid" ]] && kill -0 "$active_pid" 2>/dev/null; then
    kill -TERM "$active_pid" 2>/dev/null || true
    for _ in $(seq 1 30); do
      if ! kill -0 "$active_pid" 2>/dev/null; then
        break
      fi
      sleep 0.2
    done
    if kill -0 "$active_pid" 2>/dev/null; then
      kill -KILL "$active_pid" 2>/dev/null || true
      wait "$active_pid" 2>/dev/null || true
    else
      wait "$active_pid" 2>/dev/null || true
    fi
    active_pid=""
  fi
  for db in "${created_dbs[@]}"; do
    MYSQL_PWD="$mysql_admin_password" mysql \
      --host="$mysql_host" --port="$mysql_port" --user="$mysql_admin_user" \
      -e "DROP DATABASE IF EXISTS \`$db\`;" >/dev/null 2>&1 || true
  done
  for pfx in "${created_prefixes[@]}"; do
    cleanup_redis_prefix "$pfx"
  done
  rm -rf "$tmp_dir"
}
trap cleanup EXIT

find_free_port() {
  python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1]); s.close()'
}

gen_bcrypt_hash() {
  local raw_pw="$1"
  local jbcrypt_jar
  jbcrypt_jar="$(find "${MAVEN_REPO_LOCAL:-${HOME}/.m2/repository}/org/mindrot/jbcrypt" -name "jbcrypt-*.jar" | head -n 1)"
  [[ -n "$jbcrypt_jar" && -f "$jbcrypt_jar" ]] || { printf 'Missing jbcrypt jar in local Maven repo\n' >&2; exit 1; }
  cat > "$tmp_dir/HashGen.java" <<'EOF'
import org.mindrot.jbcrypt.BCrypt;
public class HashGen {
    public static void main(String[] args) {
        System.out.println(BCrypt.hashpw(args[0], BCrypt.gensalt(4)));
    }
}
EOF
  java -cp "$jbcrypt_jar" "$tmp_dir/HashGen.java" "$raw_pw"
}

smoke_password="SmokeAdminPass123!"
smoke_hash="$(gen_bcrypt_hash "$smoke_password")"

run_smoke_path() {
  local mode="$1"
  local jar_path="$2"
  [[ -f "$jar_path" ]] || { printf 'Missing fat-jar: %s (run mvn package -DskipTests)\n' "$jar_path" >&2; exit 1; }

  local rand_id db_name prefix port log_file body_file
  rand_id="$(python3 -c 'import uuid; print(uuid.uuid4().hex[:10])')"
  db_name="tmp_verify_smoke_${mode}_${rand_id}"
  prefix="smoke:${mode}:${rand_id}:"
  port="$(find_free_port)"
  log_file="$tmp_dir/${mode}.log"
  body_file="$tmp_dir/${mode}_body.json"

  created_dbs+=("$db_name")
  created_prefixes+=("$prefix")

  printf '==> [%s] Creating temp database %s and running migrations...\n' "$mode" "$db_name"
  MYSQL_PWD="$mysql_admin_password" mysql \
    --host="$mysql_host" --port="$mysql_port" --user="$mysql_admin_user" \
    -e "CREATE DATABASE \`$db_name\` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"

  MYSQL_HOST="$mysql_host" \
  MYSQL_PORT="$mysql_port" \
  MYSQL_DATABASE="$db_name" \
  MYSQL_USER="$mysql_admin_user" \
  MYSQL_PASSWORD="$mysql_admin_password" \
  BOOTSTRAP_ADMIN_PASSWORD_HASH="$smoke_hash" \
  "$repo_root/scripts/mall-migrate.sh" --path "$mode"

  MYSQL_PWD="$mysql_admin_password" mysql \
    --host="$mysql_host" --port="$mysql_port" --user="$mysql_admin_user" --database="$db_name" \
    -e "UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled';"

  local env_file="$tmp_dir/${mode}.env"
  cat > "$env_file" <<EOF
HTTP_HOST=127.0.0.1
HTTP_PORT=$port
HTTP_INSTANCES=1
MYSQL_HOST=$mysql_host
MYSQL_PORT=$mysql_port
MYSQL_DATABASE=$db_name
MYSQL_USER=$mysql_admin_user
MYSQL_PASSWORD=$mysql_admin_password
MYSQL_POOL_SIZE=2
MYSQL_SSL_MODE=DISABLED
REDIS_URL=$redis_url
REDIS_KEY_PREFIX=$prefix
APP_JWT_SECRET=smoke-admin-jwt-secret-${mode}-${rand_id}-32bytes
APP_MODULE_MALL_JWT_SECRET=smoke-member-jwt-secret-${mode}-${rand_id}-32bytes
APP_MODULE_MALL_PAYMENT_SECRET=smoke-payment-hmac-secret-${mode}-${rand_id}-32bytes
APP_MODULE_MALL_BCRYPT_COST=4
AUTH_BCRYPT_COST=4
APP_LEDGER_EXTENSION_ENABLED=true
APP_MODULE_MALL_OPS_RECONCILE_ENABLED=true
APP_MODULE_MALL_OPS_RECONCILE_INTERVAL_SECONDS=3600
OUTBOX_POLL_INTERVAL_MS=200
EOF

  if [[ "$mode" == "b2b2c" ]]; then
    local crypto_key
    crypto_key="$(python3 -c 'import base64, os; print(base64.b64encode(b"0123456789abcdef0123456789abcdef").decode())')"
    cat >> "$env_file" <<EOF
APP_MODULE_MALL_MERCHANT_JWT_SECRET=smoke-merchant-jwt-secret-${mode}-${rand_id}-32bytes
APP_MODULE_MALL_MERCHANT_CRYPTO_KEY=$crypto_key
APP_MODULE_MALL_B2B2C_AUTO_SETTLE_ENABLED=false
EOF
  fi

  printf '==> [%s] Starting fat-jar %s on port %s...\n' "$mode" "$(basename "$jar_path")" "$port"
  APP_ENV_FILE="$env_file" java -Xms128m -Xmx384m -jar "$jar_path" >"$log_file" 2>&1 &
  active_pid="$!"

  local base_url="http://127.0.0.1:${port}"
  local ready=0
  for _ in $(seq 1 60); do
    if ! kill -0 "$active_pid" 2>/dev/null; then
      cat "$log_file" >&2
      printf 'FAIL [%s] Fat-jar exited prematurely\n' "$mode" >&2
      exit 1
    fi
    if curl --silent --max-time 2 -o "$body_file" -w '%{http_code}' "$base_url/health/live" | grep -qx '200'; then
      ready=1
      break
    fi
    sleep 0.5
  done
  if [[ "$ready" != "1" ]]; then
    cat "$log_file" >&2
    printf 'FAIL [%s] Timed out waiting for /health/live\n' "$mode" >&2
    exit 1
  fi

  # Readiness check
  local status
  status="$(curl --silent --max-time 5 -o "$body_file" -w '%{http_code}' "$base_url/health/ready")"
  [[ "$status" == "200" ]] || { printf 'FAIL [%s] /health/ready expected 200, got %s\n' "$mode" "$status" >&2; exit 1; }
  printf 'PASS [%s] /health/live & /health/ready returned 200\n' "$mode"

  # Admin login
  status="$(curl --silent --max-time 5 -o "$body_file" -w '%{http_code}' \
    -X POST -H 'Content-Type: application/json' \
    -d "{\"username\":\"admin\",\"password\":\"$smoke_password\"}" \
    "$base_url/api/v1/auth/login")"
  [[ "$status" == "201" ]] || { cat "$body_file" >&2; printf 'FAIL [%s] admin login expected 201, got %s\n' "$mode" "$status" >&2; exit 1; }
  local token
  token="$(jq -er '.accessToken' "$body_file")"

  # Check /api/v1/system/modules
  status="$(curl --silent --max-time 5 -o "$body_file" -w '%{http_code}' \
    -H "Authorization: Bearer $token" "$base_url/api/v1/system/modules")"
  [[ "$status" == "200" ]] || { printf 'FAIL [%s] /api/v1/system/modules expected 200, got %s\n' "$mode" "$status" >&2; exit 1; }

  if [[ "$mode" == "b2c" ]]; then
    jq -e 'any(.items[]; .key == "mall" and .enabled == true)
       and any(.items[]; .key == "mall-b2c" and .enabled == true)
       and (any(.items[]; .key == "mall-b2b2c") | not)' "$body_file" >/dev/null || {
      cat "$body_file" >&2
      printf 'FAIL [b2c] /api/v1/system/modules mismatch\n' >&2
      exit 1
    }
    status="$(curl --silent --max-time 5 -o "$body_file" -w '%{http_code}' \
      -X POST -H 'Content-Type: application/json' -d '{}' \
      "$base_url/api/v1/mall/merchant/auth/login")"
    [[ "$status" == "404" ]] || { printf 'FAIL [b2c] reverse route expected 404, got %s\n' "$status" >&2; exit 1; }
  else
    jq -e 'any(.items[]; .key == "mall" and .enabled == true)
       and any(.items[]; .key == "mall-b2b2c" and .enabled == true)
       and (any(.items[]; .key == "mall-b2c") | not)' "$body_file" >/dev/null || {
      cat "$body_file" >&2
      printf 'FAIL [b2b2c] /api/v1/system/modules mismatch\n' >&2
      exit 1
    }
    status="$(curl --silent --max-time 5 -o "$body_file" -w '%{http_code}' \
      "$base_url/api/v1/mall/b2c/loyalty/me")"
    [[ "$status" == "404" ]] || { printf 'FAIL [b2b2c] reverse route expected 404, got %s\n' "$status" >&2; exit 1; }
  fi
  printf 'PASS [%s] module registry & reverse-route 404 isolation verified\n' "$mode"

  # Trigger reconcile-now and assert balanced: true
  status="$(curl --silent --max-time 10 -o "$body_file" -w '%{http_code}' \
    -X POST -H "Authorization: Bearer $token" \
    "$base_url/api/v1/mall/admin/ops/reconcile-now")"
  [[ "$status" == "200" ]] || { cat "$body_file" >&2; printf 'FAIL [%s] reconcile-now expected 200, got %s\n' "$mode" "$status" >&2; exit 1; }
  jq -e '.balanced == true and .triggerType == "MANUAL"' "$body_file" >/dev/null || {
    cat "$body_file" >&2
    printf 'FAIL [%s] reconcile-now did not return balanced=true\n' "$mode" >&2
    exit 1
  }
  printf 'PASS [%s] POST /api/v1/mall/admin/ops/reconcile-now returned balanced=true\n' "$mode"

  # Logout and stop JVM cleanly
  curl --silent --max-time 5 -o /dev/null -X POST -H "Authorization: Bearer $token" "$base_url/api/v1/auth/logout" || true
  kill -TERM "$active_pid"
  for _ in $(seq 1 30); do
    if ! kill -0 "$active_pid" 2>/dev/null; then
      break
    fi
    sleep 0.2
  done
  if kill -0 "$active_pid" 2>/dev/null; then
    kill -KILL "$active_pid" 2>/dev/null || true
  fi
  wait "$active_pid" 2>/dev/null || true
  active_pid=""

  MYSQL_PWD="$mysql_admin_password" mysql \
    --host="$mysql_host" --port="$mysql_port" --user="$mysql_admin_user" \
    -e "DROP DATABASE IF EXISTS \`$db_name\`;"
  cleanup_redis_prefix "$prefix"
  printf 'PASS [%s] graceful shutdown & cleanup complete\n' "$mode"
}

if [[ "$path_mode" == "b2c" || "$path_mode" == "all" ]]; then
  run_smoke_path "b2c" "$b2c_jar"
fi
if [[ "$path_mode" == "b2b2c" || "$path_mode" == "all" ]]; then
  run_smoke_path "b2b2c" "$b2b2c_jar"
fi

printf 'ALL FAT-JAR SMOKE CHECKS PASSED (%s)\n' "$path_mode"
