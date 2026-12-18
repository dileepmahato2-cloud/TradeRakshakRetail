package com.traderakshak.service.insights;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Every number the Insights page can ask for, with representative parameters. The tests walk all of them. */
final class InsightKeys {
    private InsightKeys() {}

    static final List<String> RULES = List.of("acc_locked", "acc_suspended", "acc_failed_signins", "acc_no_admin", "acc_dormant",
        "inst_expiring", "inst_seats", "inst_no_admin", "inst_suspended", "rd_expiring", "rd_overdue", "rd_commission", "rd_approvals",
        "ac_extra_perms", "ac_extra_super", "ac_staff_wide", "ac_changes", "al_tg_failed", "al_tg_retries", "al_feed_late", "al_lag_off",
        "al_uploads", "co_words", "co_enquiries", "co_old_issues", "se_pw_resets", "se_2fa_fail", "se_admin_others", "dm_unconfirmed");

    /** key, param pairs. */
    static List<String[]> all(LocalDate today, long someUser, long someInstitute) {
        List<String[]> k = new ArrayList<>();
        String d = today.toString(), inst = String.valueOf(someInstitute), user = String.valueOf(someUser);
        for (String s : List.of("u.total", "u.new_week", "u.new_month", "u.new_range", "u.active7", "u.active30", "u.never")) k.add(new String[]{s, ""});
        for (String c : InsightCatalog.CATEGORIES.keySet()) {
            k.add(new String[]{"u.cat", c});
            for (String s : InsightCatalog.STATUSES) k.add(new String[]{"u.cat_status", c + ":" + s});
        }
        for (String s : InsightCatalog.STATUSES) k.add(new String[]{"u.status", s});
        k.add(new String[]{"u.until", d});
        k.add(new String[]{"u.until", today.minusDays(40).toString()});
        for (String r : RULES) k.add(new String[]{r, ""});
        for (String s : List.of("s.open", "s.new_today", "s.overdue", "s.replied", "s.resolved", "s.all", "f.all", "f.rated", "f.open")) k.add(new String[]{s, ""});
        k.add(new String[]{"s.cat", ""}); k.add(new String[]{"s.cat", "Chart"});
        k.add(new String[]{"s.inst", "none"}); k.add(new String[]{"s.inst", inst});
        k.add(new String[]{"s.status", "NEW"}); k.add(new String[]{"s.status", "RESOLVED"});
        k.add(new String[]{"f.cat", "Idea"}); k.add(new String[]{"f.inst", "none"}); k.add(new String[]{"f.inst", inst});
        for (String f : InsightCatalog.FEATURES.keySet()) { k.add(new String[]{"g.feature", f}); k.add(new String[]{"g.feature_day", f + ":" + d}); }
        for (String s : List.of("g.data_views", "g.signins", "g.refused", "t.sent", "t.failed", "t.all", "e.all", "e.new", "e.converted",
                "dm.all", "dm.upcoming", "dm.converted")) k.add(new String[]{s, ""});
        k.add(new String[]{"g.heat", "1:10"}); k.add(new String[]{"g.heat", "3:14"});
        k.add(new String[]{"g.device", "mobile"}); k.add(new String[]{"g.device", "laptop"});
        k.add(new String[]{"t.inst", "none"}); k.add(new String[]{"t.inst", inst});
        k.add(new String[]{"t.inst_status", "none:SENT"}); k.add(new String[]{"t.inst_status", inst + ":FAILED"});
        k.add(new String[]{"d.referrals", user}); k.add(new String[]{"d.sales", user});
        for (String s : InsightCatalog.DEMO_STATUSES) k.add(new String[]{"dm.status", s});
        k.add(new String[]{"dm.mode", "ONLINE"}); k.add(new String[]{"dm.mode", "IN_PERSON"});
        k.add(new String[]{"dm.assigned", "none"}); k.add(new String[]{"dm.assigned", user});
        k.add(new String[]{"dm.day", d});
        return k;
    }
}
