<?php
/**
 * Plugin Name: عدّادات دلو
 * Description: يستقبل من تطبيق دلو أعداد التنزيلات فقط ويعرض مجموعها وعدد المستخدمين. لا يحفظ أي عنوان إنترنت.
 * Version: 1.0.0
 * Requires at least: 6.0
 * Requires PHP: 7.4
 * License: GPL-3.0-or-later
 */

if (!defined('ABSPATH')) {
    exit;
}

/** أقصى عدد لمستخدمين جدد في اليوم: يحمي قاعدة البيانات من إغراق متعمّد. */
const DALW_NEW_PER_DAY = 5000;
const DALW_MAX_COUNT = 1000000;
const DALW_KINDS = array('videos', 'images', 'audios', 'files');

function dalw_table() {
    global $wpdb;
    return $wpdb->prefix . 'dalw_installs';
}

register_activation_hook(__FILE__, function () {
    global $wpdb;
    require_once ABSPATH . 'wp-admin/includes/upgrade.php';
    $charset = $wpdb->get_charset_collate();
    dbDelta('CREATE TABLE ' . dalw_table() . " (
        install_id char(36) NOT NULL,
        version varchar(20) NOT NULL,
        videos bigint unsigned NOT NULL DEFAULT 0,
        images bigint unsigned NOT NULL DEFAULT 0,
        audios bigint unsigned NOT NULL DEFAULT 0,
        files bigint unsigned NOT NULL DEFAULT 0,
        first_seen datetime NOT NULL,
        last_seen datetime NOT NULL,
        PRIMARY KEY  (install_id),
        KEY first_seen (first_seen)
    ) $charset;");
});

add_action('rest_api_init', function () {
    register_rest_route('dalw/v1', '/ping', array(
        'methods' => 'POST',
        // التطبيق بلا حسابات، فالطريق عام ومحمي بالتحقق من كل قيمة.
        'permission_callback' => '__return_true',
        'callback' => 'dalw_ping',
    ));
});

function dalw_ping(WP_REST_Request $request) {
    global $wpdb;
    $refuse = new WP_Error('dalw_bad', 'bad request', array('status' => 400));
    if (strlen($request->get_body()) > 512) {
        return $refuse;
    }
    $data = $request->get_json_params();
    if (!is_array($data)) {
        return $refuse;
    }
    $id = isset($data['id']) && is_string($data['id']) ? $data['id'] : '';
    $version = isset($data['v']) && is_string($data['v']) ? $data['v'] : '';
    if (!preg_match('/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/D', $id) || !preg_match('/^[0-9][0-9a-z.\-]{0,19}$/D', $version)) {
        return $refuse;
    }
    $counts = array();
    foreach (DALW_KINDS as $kind) {
        $n = $data[$kind] ?? null;
        if (!is_int($n) || $n < 0 || $n > DALW_MAX_COUNT) {
            return $refuse;
        }
        $counts[$kind] = $n;
    }

    $table = dalw_table();
    $now = current_time('mysql', true);
    $old = $wpdb->get_row($wpdb->prepare("SELECT videos, images, audios, files FROM $table WHERE install_id = %s", $id), ARRAY_A);
    if ($old === null) {
        $today = (int) $wpdb->get_var($wpdb->prepare("SELECT COUNT(*) FROM $table WHERE first_seen >= %s", gmdate('Y-m-d 00:00:00')));
        if ($today >= DALW_NEW_PER_DAY) {
            return new WP_Error('dalw_busy', 'try later', array('status' => 429));
        }
        $done = $wpdb->insert($table, array('install_id' => $id, 'version' => $version, 'first_seen' => $now, 'last_seen' => $now) + $counts);
    } else {
        // الأعداد تراكمية على الهاتف، فلا تنقص.
        foreach (DALW_KINDS as $kind) {
            $counts[$kind] = max($counts[$kind], (int) $old[$kind]);
        }
        $done = $wpdb->update($table, array('version' => $version, 'last_seen' => $now) + $counts, array('install_id' => $id));
    }
    if ($done === false) {
        return new WP_Error('dalw_db', 'not saved', array('status' => 500));
    }
    return new WP_REST_Response(array('ok' => true), 200);
}

add_action('admin_menu', function () {
    add_menu_page('عدّادات دلو', 'عدّادات دلو', 'manage_options', 'dalw-stats', 'dalw_page', 'dashicons-download', 80);
});

function dalw_page() {
    if (!current_user_can('manage_options')) {
        return;
    }
    global $wpdb;
    $table = dalw_table();
    $sum = $wpdb->get_row("SELECT COUNT(*) AS users, COALESCE(SUM(videos),0) AS videos, COALESCE(SUM(images),0) AS images, COALESCE(SUM(audios),0) AS audios, COALESCE(SUM(files),0) AS files FROM $table", ARRAY_A);
    $month = (int) $wpdb->get_var($wpdb->prepare("SELECT COUNT(*) FROM $table WHERE last_seen >= %s", gmdate('Y-m-d H:i:s', time() - 30 * DAY_IN_SECONDS)));
    $versions = $wpdb->get_results("SELECT version, COUNT(*) AS users FROM $table GROUP BY version ORDER BY users DESC LIMIT 10", ARRAY_A);
    $cards = array(
        'المستخدمون' => $sum['users'],
        'نشطون آخر 30 يومًا' => $month,
        'فيديوهات' => $sum['videos'],
        'صور' => $sum['images'],
        'أصوات' => $sum['audios'],
        'ملفات أخرى' => $sum['files'],
    );
    echo '<div class="wrap" dir="rtl"><h1>عدّادات دلو</h1><div style="display:flex;flex-wrap:wrap;gap:12px;margin:16px 0">';
    foreach ($cards as $label => $value) {
        echo '<div class="card" style="margin:0;min-width:170px;text-align:center"><div>' . esc_html($label) . '</div><div style="font-size:32px;line-height:1.6">' . esc_html(number_format_i18n((int) $value)) . '</div></div>';
    }
    echo '</div>';
    if ($versions) {
        echo '<table class="widefat striped" style="max-width:360px"><thead><tr><th style="text-align:right">الإصدار</th><th style="text-align:right">المستخدمون</th></tr></thead><tbody>';
        foreach ($versions as $row) {
            echo '<tr><td dir="ltr" style="text-align:right">' . esc_html($row['version']) . '</td><td>' . esc_html(number_format_i18n((int) $row['users'])) . '</td></tr>';
        }
        echo '</tbody></table>';
    }
    echo '</div>';
}
