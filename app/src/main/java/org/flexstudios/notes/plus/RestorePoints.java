package org.flexstudios.notes.plus;

import android.content.Context;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/** The restore points as a short list: the latest few, and the rest by month. */
final class RestorePoints {

    /** Shown at once; a list one longer than this is shown whole. */
    static final int LATEST = 3;

    private RestorePoints() {}

    static List<Snapshot.Summary> latest(List<Snapshot.Summary> points) {
        return points.size() <= LATEST + 1 ? points : points.subList(0, LATEST);
    }

    /** What {@link #latest} leaves out, newest month first: "November 2026" -> its points. */
    static Map<String, List<Snapshot.Summary>> older(List<Snapshot.Summary> points) {
        SimpleDateFormat month = new SimpleDateFormat("LLLL yyyy", Locale.getDefault());
        Map<String, List<Snapshot.Summary>> months = new LinkedHashMap<>();
        for (Snapshot.Summary point : points.subList(latest(points).size(), points.size())) {
            String key = month.format(new Date(point.createdAt));
            List<Snapshot.Summary> in = months.get(key);
            if (in == null) months.put(key, in = new ArrayList<>());
            in.add(point);
        }
        return months;
    }

    static String detail(Snapshot.Summary point) {
        return point.itemCount + (point.itemCount == 1 ? " item" : " items")
                + (point.device == null ? "" : " \u00b7 " + point.device) + (point.pinned ? " \u00b7 kept" : "");
    }

    /** Asks which one: the latest, or a month and then one of its points. {@code dismissed} may be null. */
    static void pick(Context context, String title, List<Snapshot.Summary> points, String cancel,
                     Runnable dismissed, Consumer<Snapshot.Summary> chosen) {
        List<Snapshot.Summary> latest = latest(points);
        Map<String, List<Snapshot.Summary>> older = older(points);
        List<String> labels = labels(latest);
        if (!older.isEmpty()) labels.add("Older\u2026");
        dialog(context, title, labels, cancel, dismissed, which -> {
            if (which < latest.size()) {
                chosen.accept(latest.get(which));
                return;
            }
            List<String> months = new ArrayList<>(older.keySet()), names = new ArrayList<>();
            for (String m : months) names.add(m + "\n" + older.get(m).size() + (older.get(m).size() == 1 ? " restore point" : " restore points"));
            dialog(context, "Older restore points", names, cancel, dismissed, m -> {
                List<Snapshot.Summary> in = older.get(months.get(m));
                dialog(context, months.get(m), labels(in), cancel, dismissed, i -> chosen.accept(in.get(i)));
            });
        });
    }

    private static List<String> labels(List<Snapshot.Summary> points) {
        List<String> labels = new ArrayList<>();
        for (Snapshot.Summary point : points) labels.add(point.displayName() + "\n" + detail(point));
        return labels;
    }

    private static void dialog(Context context, String title, List<String> labels, String cancel,
                               Runnable dismissed, Consumer<Integer> chosen) {
        new MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setItems(labels.toArray(new String[0]), (d, which) -> chosen.accept(which))
                .setNegativeButton(cancel, (d, w) -> {
                    if (dismissed != null) dismissed.run();
                })
                .setCancelable(dismissed == null)
                .show();
    }
}
