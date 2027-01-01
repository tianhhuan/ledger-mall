#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C

repo_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
frontend_dir="$repo_root/frontend"
default_env_it_file="$repo_root/.env.it"

path_mode="all"
keep_logs=0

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
    --keep-logs)
      keep_logs=1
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

for cmd in java javac curl jq python3 npm npx; do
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

if [[ "$path_mode" == "b2c" || "$path_mode" == "all" ]]; then
  [[ -f "$b2c_jar" ]] || {
    printf 'Missing fat-jar: %s (please run mvn package -DskipTests first)\n' "$b2c_jar" >&2
    exit 1
  }
fi
if [[ "$path_mode" == "b2b2c" || "$path_mode" == "all" ]]; then
  [[ -f "$b2b2c_jar" ]] || {
    printf 'Missing fat-jar: %s (please run mvn package -DskipTests first)\n' "$b2b2c_jar" >&2
    exit 1
  }
fi

vite_bin="$frontend_dir/node_modules/.bin/vite"
vitest_bin="$frontend_dir/node_modules/.bin/vitest"
playwright_bin="$frontend_dir/node_modules/.bin/playwright"
[[ -x "$vite_bin" ]] || { printf 'Missing vite binary at %s (run npm install in frontend)\n' "$vite_bin" >&2; exit 1; }
[[ -x "$vitest_bin" ]] || { printf 'Missing vitest binary at %s (run npm install in frontend)\n' "$vitest_bin" >&2; exit 1; }
[[ -x "$playwright_bin" ]] || { printf 'Missing playwright binary at %s (run npm install in frontend)\n' "$playwright_bin" >&2; exit 1; }

if [[ ! -f "$frontend_dir/apps/admin/dist/index.html" ]]; then
  printf '==> Building admin dist (missing frontend/apps/admin/dist)...\n'
  npm --prefix "$frontend_dir" run build:admin
fi
if [[ ! -f "$frontend_dir/apps/merchant/dist/index.html" ]]; then
  printf '==> Building merchant dist (missing frontend/apps/merchant/dist)...\n'
  npm --prefix "$frontend_dir" run build:merchant
fi

tmp_dir="$(mktemp -d)"
active_pids=()
created_dbs=()
script_failed=0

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

redis_db_exec() {
  local op="$1"
  python3 - "$redis_url" "$op" <<'PY'
import socket, sys
from urllib.parse import urlparse

uri = urlparse(sys.argv[1])
op = sys.argv[2]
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
    if op == "flush":
        if int(db) != 15:
            raise RuntimeError(f"Refusing to FLUSHDB on non-test Redis DB {db} (expected DB 15)")
        send_cmd(s, "FLUSHDB")
        print(read_resp(f))
    elif op == "dbsize":
        send_cmd(s, "DBSIZE")
        print(read_resp(f))
    else:
        raise ValueError(f"Unsupported op: {op}")
PY
}

stop_active_pids() {
  local pid
  for pid in "${active_pids[@]}"; do
    if [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; then
      kill -TERM "$pid" 2>/dev/null || true
    fi
  done
  for pid in "${active_pids[@]}"; do
    if [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; then
      for _ in $(seq 1 30); do
        if ! kill -0 "$pid" 2>/dev/null; then
          break
        fi
        sleep 0.2
      done
      if kill -0 "$pid" 2>/dev/null; then
        kill -KILL "$pid" 2>/dev/null || true
      fi
      wait "$pid" 2>/dev/null || true
    elif [[ -n "$pid" ]]; then
      wait "$pid" 2>/dev/null || true
    fi
  done
  active_pids=()
}

cleanup() {
  local rc="$?"
  if [[ "$rc" -ne 0 ]]; then
    script_failed=1
  fi
  stop_active_pids
  local db
  for db in "${created_dbs[@]}"; do
    MYSQL_PWD="$mysql_admin_password" mysql \
      --host="$mysql_host" --port="$mysql_port" --user="$mysql_admin_user" \
      -e "DROP DATABASE IF EXISTS \`$db\`;" >/dev/null 2>&1 || true
  done
  redis_db_exec flush >/dev/null 2>&1 || true

  if [[ "$keep_logs" == "1" && "$script_failed" == "1" && -d "$tmp_dir/logs" ]]; then
    local saved_logs="$repo_root/frontend/data/e2e-logs-$(date +%Y%m%d%H%M%S)"
    mkdir -p "$saved_logs"
    cp -r "$tmp_dir/logs/." "$saved_logs/" 2>/dev/null || true
    printf 'Preserved service logs at: %s\n' "$saved_logs" >&2
  fi
  rm -rf "$tmp_dir"
}
trap cleanup EXIT
trap 'script_failed=1; exit 130' INT
trap 'script_failed=1; exit 143' TERM

alloc_four_ports() {
  python3 - <<'PY'
import socket
sockets = []
ports = []
try:
    for _ in range(4):
        s = socket.socket()
        s.bind(("127.0.0.1", 0))
        sockets.append(s)
        ports.append(str(s.getsockname()[1]))
finally:
    for s in sockets:
        s.close()
print(" ".join(ports))
PY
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

wait_http_200() {
  local label="$1"
  local url="$2"
  local pid="$3"
  local log_file="$4"
  local max_tries="${5:-60}"
  local ready=0
  for _ in $(seq 1 "$max_tries"); do
    if ! kill -0 "$pid" 2>/dev/null; then
      printf 'FAIL [%s] Process exited prematurely; tail of %s:\n' "$label" "$log_file" >&2
      tail -n 80 "$log_file" >&2 || true
      return 1
    fi
    if [[ "$(curl --silent --max-time 2 -o /dev/null -w '%{http_code}' "$url" || true)" == "200" ]]; then
      ready=1
      break
    fi
    sleep 0.5
  done
  if [[ "$ready" != "1" ]]; then
    printf 'FAIL [%s] Timed out waiting for HTTP 200 at %s; tail of %s:\n' "$label" "$url" "$log_file" >&2
    tail -n 80 "$log_file" >&2 || true
    return 1
  fi
}

mkdir -p "$tmp_dir/logs"
storefront_e2e_dist="$tmp_dir/storefront-e2e-dist"
printf '==> Building temporary Storefront E2E dist (VITE_ENABLE_MOCK_PAY=true) in %s...\n' "$storefront_e2e_dist"
(
  cd "$frontend_dir/apps/storefront"
  VITE_ENABLE_MOCK_PAY=true "$vite_bin" build --outDir "$storefront_e2e_dist" --emptyOutDir --logLevel warn
)

e2e_admin_password="E2eAdminPass123!"
e2e_admin_hash="$(gen_bcrypt_hash "$e2e_admin_password")"

run_e2e_path() {
  local mode="$1"
  local jar_path="$2"
  local test_rel_path="$3"

  local ts rand_id db_name prefix
  ts="$(date +%Y%m%d%H%M%S)"
  rand_id="$(python3 -c 'import uuid; print(uuid.uuid4().hex[:8])')"
  db_name="tmp_verify_e2e_${mode}_${ts}_${rand_id}"
  prefix="e2e:${mode}:${rand_id}:"

  local api_port admin_port merchant_port storefront_port
  read -r api_port admin_port merchant_port storefront_port <<< "$(alloc_four_ports)"

  local mode_logs="$tmp_dir/logs/$mode"
  mkdir -p "$mode_logs"
  local api_log="$mode_logs/api.log"
  local admin_log="$mode_logs/admin-preview.log"
  local merchant_log="$mode_logs/merchant-preview.log"
  local storefront_log="$mode_logs/storefront-preview.log"

  created_dbs+=("$db_name")
  printf '==> [%s] Creating temp database %s and migrating...\n' "$mode" "$db_name"
  MYSQL_PWD="$mysql_admin_password" mysql \
    --host="$mysql_host" --port="$mysql_port" --user="$mysql_admin_user" \
    -e "CREATE DATABASE \`$db_name\` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"

  MYSQL_HOST="$mysql_host" \
  MYSQL_PORT="$mysql_port" \
  MYSQL_DATABASE="$db_name" \
  MYSQL_USER="$mysql_admin_user" \
  MYSQL_PASSWORD="$mysql_admin_password" \
  BOOTSTRAP_ADMIN_PASSWORD_HASH="$e2e_admin_hash" \
  "$repo_root/scripts/mall-migrate.sh" --path "$mode"

  MYSQL_PWD="$mysql_admin_password" mysql \
    --host="$mysql_host" --port="$mysql_port" --user="$mysql_admin_user" --database="$db_name" \
    -e "UPDATE sys_config SET config_value = 'false' WHERE config_key = 'auth.captcha.enabled';"

  printf '==> [%s] Flushing Redis DB 15 before boot...\n' "$mode"
  redis_db_exec flush >/dev/null

  local payment_secret="e2e-payment-hmac-secret-${mode}-${rand_id}-32bytes"
  local env_file="$tmp_dir/${mode}.env"
  cat > "$env_file" <<EOF
HTTP_HOST=127.0.0.1
HTTP_PORT=$api_port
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
APP_JWT_SECRET=e2e-admin-jwt-secret-${mode}-${rand_id}-32bytes
APP_MODULE_MALL_JWT_SECRET=e2e-member-jwt-secret-${mode}-${rand_id}-32bytes
APP_MODULE_MALL_PAYMENT_SECRET=$payment_secret
APP_MODULE_MALL_BCRYPT_COST=4
AUTH_BCRYPT_COST=4
APP_LEDGER_EXTENSION_ENABLED=true
APP_MODULE_MALL_OPS_RECONCILE_ENABLED=true
APP_MODULE_MALL_OPS_RECONCILE_INTERVAL_SECONDS=3600
OUTBOX_POLL_INTERVAL_MS=150
EOF

  if [[ "$mode" == "b2b2c" ]]; then
    local crypto_key
    crypto_key="$(python3 -c 'import base64; print(base64.b64encode(b"0123456789abcdef0123456789abcdef").decode())')"
    cat >> "$env_file" <<EOF
APP_MODULE_MALL_MERCHANT_JWT_SECRET=e2e-merchant-jwt-secret-${mode}-${rand_id}-32bytes
APP_MODULE_MALL_MERCHANT_CRYPTO_KEY=$crypto_key
APP_MODULE_MALL_B2B2C_AUTO_SETTLE_ENABLED=false
EOF
  fi

  printf '==> [%s] Starting Fat-Jar on port %s...\n' "$mode" "$api_port"
  APP_ENV_FILE="$env_file" java -Xms128m -Xmx384m -jar "$jar_path" >"$api_log" 2>&1 &
  local api_pid="$!"
  active_pids+=("$api_pid")

  wait_http_200 "${mode}:api" "http://127.0.0.1:${api_port}/health/ready" "$api_pid" "$api_log" 80

  local api_target="http://127.0.0.1:${api_port}"
  printf '==> [%s] Starting 3 vite preview servers (admin=%s, merchant=%s, storefront=%s)...\n' \
    "$mode" "$admin_port" "$merchant_port" "$storefront_port"

  (
    cd "$frontend_dir/apps/admin"
    exec env VITE_API_TARGET="$api_target" "$vite_bin" preview --host 127.0.0.1 --port "$admin_port" --strictPort
  ) >"$admin_log" 2>&1 &
  local admin_pid="$!"
  active_pids+=("$admin_pid")

  (
    cd "$frontend_dir/apps/merchant"
    exec env VITE_API_TARGET="$api_target" "$vite_bin" preview --host 127.0.0.1 --port "$merchant_port" --strictPort
  ) >"$merchant_log" 2>&1 &
  local merchant_pid="$!"
  active_pids+=("$merchant_pid")

  (
    cd "$frontend_dir/apps/storefront"
    exec env VITE_API_TARGET="$api_target" "$vite_bin" preview --host 127.0.0.1 --port "$storefront_port" --strictPort --outDir "$storefront_e2e_dist"
  ) >"$storefront_log" 2>&1 &
  local storefront_pid="$!"
  active_pids+=("$storefront_pid")

  wait_http_200 "${mode}:admin-preview" "http://127.0.0.1:${admin_port}/" "$admin_pid" "$admin_log" 40
  wait_http_200 "${mode}:merchant-preview" "http://127.0.0.1:${merchant_port}/" "$merchant_pid" "$merchant_log" 40
  wait_http_200 "${mode}:storefront-preview" "http://127.0.0.1:${storefront_port}/" "$storefront_pid" "$storefront_log" 40
  wait_http_200 "${mode}:proxy-check" "http://127.0.0.1:${storefront_port}/health/ready" "$storefront_pid" "$storefront_log" 20

  printf '==> [%s] Running Vitest E2E suite (%s)...\n' "$mode" "$test_rel_path"
  (
    cd "$frontend_dir"
    E2E_PATH="$mode" \
    E2E_API_URL="$api_target" \
    E2E_ADMIN_URL="http://127.0.0.1:${admin_port}" \
    E2E_MERCHANT_URL="http://127.0.0.1:${merchant_port}" \
    E2E_STOREFRONT_URL="http://127.0.0.1:${storefront_port}" \
    E2E_ADMIN_USERNAME="admin" \
    E2E_ADMIN_PASSWORD="$e2e_admin_password" \
    E2E_MOCK_PAY_SECRET="$payment_secret" \
    VITE_ENABLE_MOCK_PAY="true" \
    "$vitest_bin" run --config "$frontend_dir/vitest.e2e.config.ts" "$test_rel_path"
  )

  printf '==> [%s] Running Playwright browser smoke suite...\n' "$mode"
  (
    cd "$frontend_dir"
    E2E_PATH="$mode" \
    E2E_API_URL="$api_target" \
    E2E_ADMIN_URL="http://127.0.0.1:${admin_port}" \
    E2E_MERCHANT_URL="http://127.0.0.1:${merchant_port}" \
    E2E_STOREFRONT_URL="http://127.0.0.1:${storefront_port}" \
    E2E_ADMIN_USERNAME="admin" \
    E2E_ADMIN_PASSWORD="$e2e_admin_password" \
    E2E_MOCK_PAY_SECRET="$payment_secret" \
    "$playwright_bin" test --config "$frontend_dir/playwright.config.ts"
  )

  printf '==> [%s] Stopping processes and cleaning DB/Redis...\n' "$mode"
  stop_active_pids

  MYSQL_PWD="$mysql_admin_password" mysql \
    --host="$mysql_host" --port="$mysql_port" --user="$mysql_admin_user" \
    -e "DROP DATABASE IF EXISTS \`$db_name\`;"
  # Remove dropped db from created_dbs
  local remaining_dbs=()
  local d
  for d in "${created_dbs[@]}"; do
    [[ "$d" == "$db_name" ]] || remaining_dbs+=("$d")
  done
  created_dbs=("${remaining_dbs[@]}")

  redis_db_exec flush >/dev/null
  local dbsize
  dbsize="$(redis_db_exec dbsize)"
  [[ "$dbsize" == "0" ]] || { printf 'FAIL [%s] Redis DB 15 not empty after flush (DBSIZE=%s)\n' "$mode" "$dbsize" >&2; exit 1; }
  printf 'PASS [%s] Full-stack E2E & cleanup complete (Redis DBSIZE=%s)\n' "$mode" "$dbsize"
}

if [[ "$path_mode" == "b2c" || "$path_mode" == "all" ]]; then
  run_e2e_path "b2c" "$b2c_jar" "tests/e2e/pathA.e2e.ts"
fi

if [[ "$path_mode" == "b2b2c" || "$path_mode" == "all" ]]; then
  run_e2e_path "b2b2c" "$b2b2c_jar" "tests/e2e/pathB.e2e.ts"
fi

printf 'ALL FULL-STACK E2E SUITES PASSED (%s)\n' "$path_mode"
