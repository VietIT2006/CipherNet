#!/usr/bin/env bash
#
# Chuẩn bị Azure VM (Ubuntu Server 24.04 LTS, 1 GiB RAM) để chạy udp-server.jar.
# Có thể chạy lại nhiều lần. Phải chạy bằng root:
#
#   sudo bash setup-vm.sh
#
# Biến môi trường tùy chọn:
#   DB_PASS            Mật khẩu MySQL của ciphernet_user.
#   ALLOWED_CLIENT_IP  IPv4 hoặc CIDR được phép gửi tới UDP 9876 (chỉ áp dụng cho UFW).
#
# Truyền biến qua sudo mà không để mật khẩu lọt vào lịch sử lệnh hoặc /var/log/auth.log:
#
#   read -rsp 'DB_PASS: ' DB_PASS && echo && export DB_PASS
#   sudo --preserve-env=DB_PASS,ALLOWED_CLIENT_IP bash setup-vm.sh

set -euo pipefail

readonly APP_USER="ciphernet"
readonly APP_DIR="/opt/ciphernet"
readonly STORAGE_DIR="${APP_DIR}/server_storage"
readonly DB_APP_USER="ciphernet_user"
readonly UDP_PORT="9876"
readonly SWAP_FILE="/swapfile"
readonly SWAP_SIZE_MB=2048
readonly RAM_THRESHOLD_KB=1572864      # 1.5 GiB
readonly SWAP_MIN_KB=2000000           # swap 2 GiB (trừ phần header)

SCHEMA_FILE=""
DB_NAME=""
SECRET=""

log()  { printf '[INFO] %s\n' "$*"; }
step() { printf '\n==> %s\n' "$*"; }
warn() { printf '[WARN] %s\n' "$*" >&2; }
die()  { printf '[ERROR] %s\n' "$*" >&2; exit 1; }

trap 'printf "[ERROR] Script dừng tại dòng %s.\n" "$LINENO" >&2' ERR

require_environment() {
    [[ ${EUID} -eq 0 ]] || die "Phải chạy bằng root: sudo bash $0"
    [[ -r /etc/os-release ]] || die "Không đọc được /etc/os-release. Script chỉ dành cho Ubuntu."
    local os_id os_version
    os_id=$(. /etc/os-release && printf '%s' "${ID:-}")
    os_version=$(. /etc/os-release && printf '%s' "${VERSION_ID:-}")
    [[ ${os_id} == "ubuntu" ]] || die "Chỉ hỗ trợ Ubuntu (phát hiện: ${os_id:-không rõ})."
    [[ ${os_version} == "24.04" ]] || warn "Script viết cho Ubuntu 24.04, đang chạy ${os_version}."
}

validate_inputs() {
    if [[ -n ${SECRET} ]]; then
        # Giới hạn ký tự để dùng an toàn trong cả câu lệnh SQL lẫn EnvironmentFile của systemd.
        [[ ${SECRET} =~ ^[A-Za-z0-9_@%+=.,:!^-]{12,128}$ ]] \
            || die "DB_PASS phải dài 12-128 ký tự, chỉ gồm chữ, số và _ @ % + = . , : ! ^ -"
    fi
    if [[ -n ${ALLOWED_CLIENT_IP:-} ]]; then
        local ipv4='^((25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])\.){3}(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])(/(3[0-2]|[12]?[0-9]))?$'
        [[ ${ALLOWED_CLIENT_IP} =~ ${ipv4} ]] \
            || die "ALLOWED_CLIENT_IP phải là địa chỉ IPv4 hoặc CIDR: ${ALLOWED_CLIENT_IP}"
    fi
}

# ---------------------------------------------------------------- Schema

find_schema() {
    local script_dir candidate invoker_home=""
    script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
    if [[ -n ${SUDO_USER:-} ]]; then
        invoker_home=$(getent passwd "${SUDO_USER}" | cut -d: -f6)
    fi

    for candidate in \
        "${script_dir}/../../architecture/database/schema.sql" \
        "${PWD}/architecture/database/schema.sql" \
        ${invoker_home:+"${invoker_home}/schema.sql"} \
        "${HOME}/schema.sql"; do
        if [[ -f ${candidate} ]]; then
            printf '%s\n' "${candidate}"
            return 0
        fi
    done
    return 1
}

# In ra tên database duy nhất mà schema khai báo; trả về lỗi nếu không xác định được.
read_db_name() {
    awk '
        { sub(/\r$/, ""); sub(/--.*/, ""); gsub(/[`;]/, " ") }
        toupper($1) == "CREATE" && toupper($2) == "DATABASE" {
            name = (toupper($3) == "IF") ? $6 : $3
            if (!(name in created)) { created[name] = 1; count++; db = name }
        }
        toupper($1) == "USE" { used[$2] = 1 }
        END {
            if (count != 1) exit 1
            for (u in used) if (u != db) exit 1
            if (db !~ /^[A-Za-z0-9_]+$/ || length(db) > 64) exit 1
            if (tolower(db) ~ /^(mysql|sys|information_schema|performance_schema)$/) exit 1
            print db
        }
    ' "$1"
}

# Biến schema thành phiên bản không phá hủy dữ liệu: bỏ DROP TABLE, chỉ tạo bảng còn thiếu.
safe_schema() {
    awk '
        { sub(/\r$/, "") }
        toupper($0) ~ /^[ \t]*DROP[ \t]+TABLE[ \t]+IF[ \t]+EXISTS[ \t]+[`A-Z0-9_]+[ \t]*;[ \t]*(--.*)?$/ { next }
        toupper($0) ~ /^[ \t]*CREATE[ \t]+TABLE[ \t]/ && toupper($0) !~ /IF[ \t]+NOT[ \t]+EXISTS/ {
            match(toupper($0), /CREATE[ \t]+TABLE[ \t]+/)
            $0 = substr($0, 1, RSTART + RLENGTH - 1) "IF NOT EXISTS " substr($0, RSTART + RLENGTH)
        }
        { print }
    ' "$1"
}

# Thất bại nếu sau khi lọc vẫn còn lệnh có thể làm mất dữ liệu (bỏ qua chú thích và chuỗi).
assert_non_destructive() {
    local leftover
    leftover=$(safe_schema "$1" \
        | sed -e "s/'[^']*'//g" -e 's/--.*//' \
        | grep -Eiw 'DROP|TRUNCATE|DELETE|REPLACE' || true)
    [[ -z ${leftover} ]] || die "Schema chứa lệnh có thể làm mất dữ liệu, không nạp tự động: ${leftover}"
}

load_schema_info() {
    step "Đọc schema database"
    SCHEMA_FILE=$(find_schema) \
        || die "Không tìm thấy architecture/database/schema.sql hoặc ~/schema.sql. Hãy chép schema.sql lên VM."
    DB_NAME=$(read_db_name "${SCHEMA_FILE}") \
        || die "Không xác định được tên database hợp lệ trong ${SCHEMA_FILE} (cần đúng một CREATE DATABASE, khớp với USE)."
    assert_non_destructive "${SCHEMA_FILE}"
    log "Schema: ${SCHEMA_FILE}"
    log "Database: ${DB_NAME}"
}

# ---------------------------------------------------------------- Swap

ensure_fstab_swap() {
    if awk -v f="${SWAP_FILE}" '$1 == f && $3 == "swap" { found = 1 } END { exit !found }' /etc/fstab; then
        log "/etc/fstab đã có cấu hình ${SWAP_FILE}."
        return
    fi
    # Đảm bảo không nối vào cuối một dòng chưa có ký tự xuống dòng.
    if [[ -s /etc/fstab && -n $(tail -c 1 /etc/fstab) ]]; then
        printf '\n' >> /etc/fstab
    fi
    printf '%s none swap sw 0 0\n' "${SWAP_FILE}" >> /etc/fstab
    log "Đã thêm ${SWAP_FILE} vào /etc/fstab."
}

swap_file_active() {
    awk -v f="${SWAP_FILE}" '$1 == f { found = 1 } END { exit !found }' /proc/swaps
}

setup_swap() {
    step "Kiểm tra RAM và swap"
    local ram_kb swap_kb
    ram_kb=$(awk '/^MemTotal:/ { print $2 }' /proc/meminfo)
    swap_kb=$(awk '/^SwapTotal:/ { print $2 }' /proc/meminfo)
    log "RAM: $((ram_kb / 1024)) MiB, swap đang bật: $((swap_kb / 1024)) MiB."

    # /swapfile đang bật (có thể từ lần chạy trước bị ngắt): chỉ cần bảo đảm còn sau reboot.
    if swap_file_active; then
        ensure_fstab_swap
    fi
    if (( ram_kb >= RAM_THRESHOLD_KB )); then
        log "RAM từ 1.5 GiB trở lên, không cần tạo swap."
        return
    fi
    if (( swap_kb >= SWAP_MIN_KB )); then
        log "Đã có đủ swap, bỏ qua."
        return
    fi
    swap_file_active \
        && die "${SWAP_FILE} đang bật nhưng tổng swap dưới 2 GiB. Hãy tự xử lý (swapoff rồi xóa) và chạy lại."

    if [[ -e ${SWAP_FILE} ]]; then
        local size_bytes
        size_bytes=$(stat -c %s "${SWAP_FILE}")
        if [[ $(blkid -p -s TYPE -o value "${SWAP_FILE}" || true) != "swap" ]] \
            || (( size_bytes < SWAP_SIZE_MB * 1024 * 1024 )); then
            die "${SWAP_FILE} đã tồn tại nhưng không phải swap file 2 GiB. Không ghi đè; hãy kiểm tra thủ công."
        fi
    else
        local free_mb
        free_mb=$(df -Pm / | awk 'NR == 2 { print $4 }')
        (( free_mb > SWAP_SIZE_MB + 1024 )) || die "Đĩa chỉ còn ${free_mb} MiB, không đủ tạo swap 2 GiB."
        # Tạo ở tệp tạm rồi đổi tên, để lần chạy bị ngắt giữa chừng không để lại /swapfile hỏng.
        rm -f "${SWAP_FILE}.tmp"
        fallocate -l "${SWAP_SIZE_MB}M" "${SWAP_FILE}.tmp"
        chmod 600 "${SWAP_FILE}.tmp"
        mkswap "${SWAP_FILE}.tmp" > /dev/null
        mv "${SWAP_FILE}.tmp" "${SWAP_FILE}"
    fi

    chown root:root "${SWAP_FILE}"
    chmod 600 "${SWAP_FILE}"
    swapon "${SWAP_FILE}"
    ensure_fstab_swap
    log "Đã bật swap 2 GiB tại ${SWAP_FILE}."
}

# ---------------------------------------------------------------- Gói, user, thư mục

install_packages() {
    step "Cài đặt OpenJDK 17 và MySQL Server"
    export DEBIAN_FRONTEND=noninteractive
    export NEEDRESTART_MODE=a
    apt-get -o DPkg::Lock::Timeout=300 update
    apt-get -o DPkg::Lock::Timeout=300 install -y openjdk-17-jre-headless mysql-server
    [[ -x /usr/bin/java ]] || die "Không tìm thấy /usr/bin/java sau khi cài đặt."
    local java_version
    java_version=$(/usr/bin/java -version 2>&1)
    if [[ ! ${java_version} =~ version\ \"(1[7-9]|[2-9][0-9]) ]]; then
        die "/usr/bin/java cũ hơn Java 17. Chạy: update-alternatives --config java"
    fi
}

start_mysql() {
    step "Khởi động MySQL và bật tự khởi động"
    systemctl enable mysql
    systemctl start mysql
    local attempt
    for attempt in $(seq 1 30); do
        if mysqladmin --protocol=socket -uroot ping > /dev/null 2>&1; then
            log "MySQL đã sẵn sàng."
            return
        fi
        sleep 2
    done
    die "MySQL không phản hồi sau 60 giây. Xem: journalctl -u mysql"
}

setup_user_and_dirs() {
    step "Tạo system user và thư mục ứng dụng"
    if id "${APP_USER}" > /dev/null 2>&1; then
        log "User ${APP_USER} đã tồn tại."
        getent group "${APP_USER}" > /dev/null || die "User ${APP_USER} tồn tại nhưng thiếu group ${APP_USER}."
    else
        local group_opt=(--user-group)
        if getent group "${APP_USER}" > /dev/null; then
            group_opt=(--gid "${APP_USER}")
        fi
        useradd --system "${group_opt[@]}" --no-create-home --home-dir "${APP_DIR}" \
            --shell /usr/sbin/nologin "${APP_USER}"
        log "Đã tạo user ${APP_USER}."
    fi

    # Thư mục ứng dụng thuộc root (service không sửa được JAR); chỉ server_storage cho phép ghi.
    install -d -o root -g "${APP_USER}" -m 0750 "${APP_DIR}"
    install -d -o "${APP_USER}" -g "${APP_USER}" -m 0750 "${STORAGE_DIR}"
    chown -R "${APP_USER}:${APP_USER}" "${STORAGE_DIR}"
}

# ---------------------------------------------------------------- Database

# SQL được truyền qua stdin để mật khẩu không xuất hiện trong danh sách tiến trình.
mysql_root() {
    mysql --protocol=socket -uroot --default-character-set=utf8mb4 --batch --skip-column-names "$@"
}

setup_database() {
    step "Tạo database, nạp schema và tài khoản MySQL"
    printf 'CREATE DATABASE IF NOT EXISTS `%s` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;\n' "${DB_NAME}" \
        | mysql_root
    safe_schema "${SCHEMA_FILE}" | mysql_root
    log "Đã nạp schema (giữ nguyên các bảng và dữ liệu đã có)."

    local user_count generated=0
    user_count=$(printf "SELECT COUNT(*) FROM mysql.user WHERE user='%s' AND host='localhost';\n" "${DB_APP_USER}" \
        | mysql_root)

    if [[ -z ${SECRET} && ${user_count} == "0" ]]; then
        # Chỉ hiển thị ra terminal, không qua stdout để không lọt vào tệp log khi chuyển hướng.
        { : > /dev/tty; } 2> /dev/null \
            || die "Không có terminal để hiển thị mật khẩu. Hãy cung cấp biến DB_PASS."
        SECRET="Aa1_$(openssl rand -hex 24)"
        generated=1
    fi

    if [[ ${user_count} == "0" ]]; then
        printf "CREATE USER '%s'@'localhost' IDENTIFIED BY '%s';\n" "${DB_APP_USER}" "${SECRET}" | mysql_root
        log "Đã tạo tài khoản MySQL ${DB_APP_USER}@localhost."
        if (( generated )); then
            printf '\n*** Mật khẩu MySQL của %s (chỉ hiển thị một lần, hãy lưu lại): %s ***\n\n' \
                "${DB_APP_USER}" "${SECRET}" > /dev/tty
        fi
    elif [[ -n ${SECRET} ]]; then
        printf "ALTER USER '%s'@'localhost' IDENTIFIED BY '%s';\n" "${DB_APP_USER}" "${SECRET}" | mysql_root
        log "Đã cập nhật mật khẩu theo DB_PASS. Nhớ sửa DB_PASSWORD trong ${APP_DIR}/.env."
    else
        log "Tài khoản ${DB_APP_USER} đã tồn tại, giữ nguyên mật khẩu (đặt DB_PASS nếu muốn đổi)."
    fi
    SECRET=""

    printf 'GRANT SELECT, INSERT, UPDATE, DELETE, CREATE ON `%s`.* TO '\''%s'\''@'\''localhost'\'';\n' \
        "${DB_NAME//_/\\_}" "${DB_APP_USER}" | mysql_root
    log "Đã cấp quyền trên database ${DB_NAME}."
}

# ---------------------------------------------------------------- Firewall

setup_firewall() {
    step "Cấu hình UFW"
    local status=""
    if command -v ufw > /dev/null 2>&1; then
        status=$(LC_ALL=C ufw status)
    fi
    if [[ ${status} != *"Status: active"* ]]; then
        warn "UFW không bật, không thay đổi firewall. Hãy giới hạn truy cập bằng Azure Network Security Group."
        return
    fi

    ufw allow 22/tcp
    if [[ -n ${ALLOWED_CLIENT_IP:-} ]]; then
        # Gỡ rule mở cho mọi IP (nếu có), nếu không giới hạn nguồn sẽ vô tác dụng.
        ufw delete allow "${UDP_PORT}/udp"
        ufw allow from "${ALLOWED_CLIENT_IP}" to any port "${UDP_PORT}" proto udp
        log "UDP ${UDP_PORT} được phép từ ${ALLOWED_CLIENT_IP}."
        warn "Các rule giới hạn IP cũ (nếu có) vẫn còn. Kiểm tra bằng: ufw status numbered"
    elif LC_ALL=C ufw show added | grep -E "from [0-9].* port ${UDP_PORT} proto udp" > /dev/null; then
        warn "Đã có rule giới hạn nguồn cho UDP ${UDP_PORT}; giữ nguyên, không mở cho mọi IP."
    else
        ufw allow "${UDP_PORT}/udp"
        warn "UDP ${UDP_PORT} đang mở cho MỌI IP. Server không xác thực client: ai cũng có thể ghi/ghi đè tệp"
        warn "hoặc làm đầy đĩa. Nên chạy lại với ALLOWED_CLIENT_IP và giới hạn nguồn trong Azure NSG."
    fi
}

main() {
    # Giữ mật khẩu trong biến cục bộ của shell, không truyền xuống các tiến trình con.
    SECRET="${DB_PASS:-}"
    unset DB_PASS

    require_environment
    validate_inputs
    load_schema_info
    setup_swap
    install_packages
    start_mysql
    setup_user_and_dirs
    setup_database
    setup_firewall

    step "Hoàn tất"
    log "Tiếp theo: chép udp-server.jar, .env và ciphernet-server.service vào VM."
    log "DB_URL dùng database: ${DB_NAME}, DB_USER: ${DB_APP_USER}."
}

if [[ ${BASH_SOURCE[0]} == "$0" ]]; then
    main "$@"
fi
