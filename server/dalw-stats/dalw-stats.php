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
const DALW_MAX_COUNT = 20000;
/** أقصى زيادة لكل نوع في الإرسال الواحد، وما زاد يُحسب في الإرسال التالي. */
const DALW_MAX_GROWTH = 3000;
/** فيديوهات أكثر من هذا يجب أن يكون لها حجم: ميغا واحد لكل 20 فيديو على الأقل. */
const DALW_FREE_VIDEOS = 1000;
const DALW_FIRST_VERSION = '1.4.0';
const DALW_KINDS = array('videos', 'images', 'audios', 'files');
/** مجموع الحجم والمدة: لا ترسلهما النسخ الأقدم من 1.5.5. */
const DALW_SUMS = array('mb', 'minutes');
const DALW_MAX_SUM = 5000000;

function dalw_table() {
    global $wpdb;
    return $wpdb->prefix . 'dalw_installs';
}

/** ينشئ الجدول مرة واحدة، سواء حُمّل الملف كإضافة أو من القالب. */
add_action('init', function () {
    if (get_option('dalw_stats_db') === '2') {
        return;
    }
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
        mb bigint unsigned NOT NULL DEFAULT 0,
        minutes bigint unsigned NOT NULL DEFAULT 0,
        first_seen datetime NOT NULL,
        last_seen datetime NOT NULL,
        PRIMARY KEY  (install_id),
        KEY first_seen (first_seen)
    ) $charset;");
    update_option('dalw_stats_db', '2');
});

/** رقم الإصدار بلا لاحقة (1.6.2-beta تصير 1.6.2)، أو نص فارغ إن لم يكن بين أول إصدار والإصدار الفرعي الذي يلي الحالي. */
function dalw_version_core($version) {
    if (!preg_match('/^(\d{1,3}\.\d{1,3}\.\d{1,3})(?:-[0-9a-z.\-]+)?$/D', (string) $version, $m)) {
        return '';
    }
    $last = explode('.', defined('DALW_APP_VERSION') ? DALW_APP_VERSION : '1.99.0');
    // إصدار فرعي تالٍ مقبول، حتى لا تُرفض نسخة نُشرت قبل تحديث الموقع.
    $last[1]++;
    $last[2] = 99;
    return version_compare($m[1], DALW_FIRST_VERSION, '>=') && version_compare($m[1], implode('.', $last), '<=') ? $m[1] : '';
}

/** النسخ التي ترسل الحجم. */
function dalw_sends_size($version) {
    $core = dalw_version_core($version);
    return $core !== '' && version_compare($core, '1.5.5', '>=');
}

/** شرط السجلات السليمة: القاعدة نفسها التي يفحص بها dalw_ping كل إرسال. لا يُحذف شيء. */
function dalw_where() {
    global $wpdb;
    $quote = function ($list) use ($wpdb) {
        return $list ? $wpdb->prepare(implode(',', array_fill(0, count($list), '%s')), array_values($list)) : "''";
    };
    $good = array_filter($wpdb->get_col('SELECT DISTINCT version FROM ' . dalw_table()), 'dalw_version_core');
    $where = 'version IN (' . $quote($good) . ')';
    foreach (DALW_KINDS as $kind) {
        $where .= " AND $kind <= " . DALW_MAX_COUNT;
    }
    foreach (DALW_SUMS as $kind) {
        $where .= " AND $kind <= " . DALW_MAX_SUM;
    }
    return '(' . $where . ' AND NOT (videos > ' . DALW_FREE_VIDEOS . ' AND mb * 20 < videos AND version IN (' . $quote(array_filter($good, 'dalw_sends_size')) . ')))';
}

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
    if (!preg_match('/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/D', $id) || strlen($version) > 20 || dalw_version_core($version) === '') {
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
    foreach (DALW_SUMS as $kind) {
        $n = $data[$kind] ?? 0;
        if (!is_int($n) || $n < 0 || $n > DALW_MAX_SUM) {
            return $refuse;
        }
        $counts[$kind] = $n;
    }
    if ($counts['videos'] > DALW_FREE_VIDEOS && $counts['mb'] * 20 < $counts['videos'] && dalw_sends_size($version)) {
        return $refuse;
    }

    $table = dalw_table();
    $now = current_time('mysql', true);
    $old = $wpdb->get_row($wpdb->prepare("SELECT videos, images, audios, files, mb, minutes FROM $table WHERE install_id = %s", $id), ARRAY_A);
    foreach (DALW_KINDS as $kind) {
        $counts[$kind] = min($counts[$kind], (int) ($old[$kind] ?? 0) + DALW_MAX_GROWTH);
    }
    if ($old === null) {
        $today = (int) $wpdb->get_var($wpdb->prepare("SELECT COUNT(*) FROM $table WHERE first_seen >= %s", gmdate('Y-m-d 00:00:00')));
        if ($today >= DALW_NEW_PER_DAY) {
            return new WP_Error('dalw_busy', 'try later', array('status' => 429));
        }
        $done = $wpdb->insert($table, array('install_id' => $id, 'version' => $version, 'first_seen' => $now, 'last_seen' => $now) + $counts);
    } else {
        // الأعداد تراكمية على الهاتف، فلا تنقص.
        foreach (array_merge(DALW_KINDS, DALW_SUMS) as $kind) {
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

function dalw_totals() {
    global $wpdb;
    $table = dalw_table();
    return $wpdb->get_row("SELECT COUNT(*) AS users, COALESCE(SUM(videos),0) AS videos, COALESCE(SUM(images),0) AS images, COALESCE(SUM(audios),0) AS audios, COALESCE(SUM(files),0) AS files, COALESCE(SUM(mb),0) AS mb, COALESCE(SUM(minutes),0) AS minutes FROM $table WHERE " . dalw_where(), ARRAY_A);
}

/** نص البريد اليومي: المجموع، وما زاد منذ البريد السابق. */
function dalw_daily() {
    global $wpdb;
    $table = dalw_table();
    $where = dalw_where();
    $now = array_map('intval', dalw_totals());
    // إن نقص المجموع (سجل استُبعد) فالجديد صفر اليوم، ويُحفظ المجموع الصحيح فيعود الحساب غدًا.
    $old = (array) get_option('dalw_daily_last', array());
    $active = (int) $wpdb->get_var($wpdb->prepare("SELECT COUNT(*) FROM $table WHERE $where AND last_seen >= %s", gmdate('Y-m-d H:i:s', time() - DAY_IN_SECONDS)));
    $names = array('users' => 'المستخدمون', 'videos' => 'فيديوهات', 'images' => 'صور', 'audios' => 'صوتيات', 'files' => 'ملفات أخرى', 'mb' => 'الحجم', 'minutes' => 'المدة');
    $show = function ($k, $n) {
        if ($k === 'mb') {
            return $n < 1024 ? number_format($n) . ' ميغا' : number_format($n / 1024, 1) . ' غيغا';
        }
        return $k === 'minutes' ? ($n < 60 ? $n . ' دقيقة' : number_format($n / 60, 1) . ' ساعة') : number_format($n);
    };
    $text = 'أرقام دلو، ' . wp_date('Y/m/d') . "\n\nاتصلوا آخر 24 ساعة: " . number_format($active) . "\n";
    foreach ($names as $k => $label) {
        $new = max(0, $now[$k] - (int) ($old[$k] ?? 0));
        $text .= $label . ': ' . $show($k, $now[$k]) . ' (الجديد: ' . $show($k, $new) . ")\n";
    }
    update_option('dalw_daily_last', $now, false);
    return $text . "\nالنسخ:\n" . implode("\n", array_map(function ($v) {
        return 'الإصدار ' . $v['version'] . ': ' . $v['users'];
    }, $wpdb->get_results("SELECT version, COUNT(*) AS users FROM $table WHERE $where GROUP BY version ORDER BY users DESC LIMIT 8", ARRAY_A))) . "\n";
}

function dalw_page() {
    if (!current_user_can('manage_options')) {
        return;
    }
    global $wpdb;
    $table = dalw_table();
    $where = dalw_where();
    $sum = dalw_totals();
    $out = (int) $wpdb->get_var("SELECT COUNT(*) FROM $table") - (int) $sum['users'];
    $month = (int) $wpdb->get_var($wpdb->prepare("SELECT COUNT(*) FROM $table WHERE $where AND last_seen >= %s", gmdate('Y-m-d H:i:s', time() - 30 * DAY_IN_SECONDS)));
    $versions = $wpdb->get_results("SELECT version, COUNT(*) AS users FROM $table WHERE $where GROUP BY version ORDER BY users DESC LIMIT 10", ARRAY_A);
    $cards = array(
        'المستخدمون' => $sum['users'],
        'نشطون آخر 30 يومًا' => $month,
        'فيديوهات' => $sum['videos'],
        'صور' => $sum['images'],
        'أصوات' => $sum['audios'],
        'ملفات أخرى' => $sum['files'],
        // الأرقام الصغيرة تظهر كما هي، ولا تُقرَّب إلى الصفر.
        $sum['mb'] < 1024 ? 'الحجم (ميغابايت)' : 'الحجم (غيغابايت)' => $sum['mb'] < 1024 ? $sum['mb'] : round($sum['mb'] / 1024),
        $sum['minutes'] < 60 ? 'المدة (دقيقة)' : 'المدة (ساعة)' => $sum['minutes'] < 60 ? $sum['minutes'] : round($sum['minutes'] / 60),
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
    if ($out > 0) {
        echo '<p>سجلات مستبعدة: ' . esc_html(number_format_i18n($out)) . '</p>';
    }
    echo '</div>';
}

/*
 * الاقتراحات ورسائل التواصل وتقارير الأعطال: تُحفظ في جدول بلوحة التحكم وتُرسل لبريد المدير.
 * لا يرسلها التطبيق إلا حين يضغط المستخدم «إرسال». لا نحفظ عنوان الإنترنت.
 */
const DALW_MESSAGES_PER_DAY = 500;
const DALW_MAILS_PER_DAY = 100;

add_action('init', function () {
    register_post_type('dalw_message', array(
        'labels' => array('name' => 'رسائل دلو', 'singular_name' => 'رسالة', 'menu_name' => 'رسائل دلو', 'search_items' => 'بحث', 'not_found' => 'لا رسائل بعد'),
        'public' => false,
        'show_ui' => true,
        'show_in_rest' => false,
        'menu_icon' => 'dashicons-email',
        'menu_position' => 81,
        'supports' => array('title', 'editor'),
        'capability_type' => 'page',
        'capabilities' => array('create_posts' => 'do_not_allow'),
        'map_meta_cap' => true,
    ));
});

add_action('rest_api_init', function () {
    register_rest_route('dalw/v1', '/feedback', array(
        'methods' => 'POST',
        'permission_callback' => '__return_true',
        'callback' => 'dalw_feedback',
    ));
});

function dalw_feedback(WP_REST_Request $request) {
    $refuse = new WP_Error('dalw_bad', 'bad request', array('status' => 400));
    if (strlen($request->get_body()) > 40000) {
        return $refuse;
    }
    $data = $request->get_json_params();
    if (!is_array($data)) {
        return $refuse;
    }
    $kinds = array('suggestion' => 'اقتراح', 'problem' => 'مشكلة', 'contact' => 'تواصل');
    $kind = isset($data['kind']) && is_string($data['kind']) ? $data['kind'] : '';
    if (!isset($kinds[$kind])) {
        return $refuse;
    }
    $field = function ($name, $max) use ($data) {
        $v = isset($data[$name]) && is_string($data[$name]) ? sanitize_textarea_field($data[$name]) : '';
        return mb_substr($v, 0, $max);
    };
    $text = $field('text', 3000);
    $report = $field('report', 4000);
    if ($text === '' && $report === '') {
        return $refuse;
    }

    $key = 'dalw_messages_' . gmdate('Ymd');
    $today = (int) get_transient($key);
    if ($today >= DALW_MESSAGES_PER_DAY) {
        return new WP_Error('dalw_busy', 'try later', array('status' => 429));
    }
    set_transient($key, $today + 1, DAY_IN_SECONDS);

    $contact = sanitize_text_field($field('contact', 120));
    $android = isset($data['android']) && is_int($data['android']) ? $data['android'] : 0;
    $body = $text
        . ($contact !== '' ? "\n\nللرد: $contact" : '')
        . "\n\nالإصدار: " . $field('v', 20) . " · أندرويد: $android · الجهاز: " . $field('device', 60)
        . ($report !== '' ? "\n\n---- التقرير ----\n$report" : '');
    $title = $kinds[$kind] . ': ' . mb_substr($text !== '' ? $text : $report, 0, 60);

    $id = wp_insert_post(wp_slash(array('post_type' => 'dalw_message', 'post_status' => 'private', 'post_title' => $title, 'post_content' => $body)));
    if (!$id || is_wp_error($id)) {
        return new WP_Error('dalw_db', 'not saved', array('status' => 500));
    }
    if ($today < DALW_MAILS_PER_DAY) {
        $headers = is_email($contact) ? array('Reply-To: ' . $contact) : array();
        // بعض الاستضافات تعطل mail()، فيرمي wp_mail خطأ قاتلًا. الرسالة محفوظة، فلا يفشل الطلب.
        try {
            wp_mail(get_option('admin_email'), 'دلو - ' . $title, $body, $headers);
        } catch (Throwable $e) {
            error_log('dalw mail: ' . $e->getMessage());
        }
    }
    return new WP_REST_Response(array('ok' => true), 200);
}
