package com.gathin.tvhome;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import java.util.List;

/** Deep links and package resolution targeting Nuvio+IPTV first, with official/launcher fallbacks. */
final class NuvioLinks {
    static final String[] PACKAGES = {"com.nuvio.tv", "com.nuvio.app", "com.nuvio.tv.launcher"};

    private NuvioLinks() { }

    static String resolvePackage(PackageManager pm) {
        if (pm == null) return null;
        for (String pkg : PACKAGES) {
            try {
                if (pm.getApplicationInfo(pkg, 0).enabled) return pkg;
            } catch (PackageManager.NameNotFoundException ignored) { }
        }
        Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse("nuvio://detail/movie/tt0000000"));
        List<ResolveInfo> handlers = pm.queryIntentActivities(probe, 0);
        if (handlers != null) for (ResolveInfo info : handlers) {
            if (info.activityInfo != null && info.activityInfo.packageName != null) {
                return info.activityInfo.packageName;
            }
        }
        return null;
    }

    static Intent detailIntent(PackageManager pm, String type, String id) {
        String normalizedType = "series".equals(type) || "show".equals(type) ? "series" : "movie";
        if (id == null || !id.matches("[A-Za-z0-9][A-Za-z0-9:._-]{0,199}")) {
            throw new IllegalArgumentException("Invalid content id");
        }
        Uri uri = new Uri.Builder().scheme("nuvio").authority("detail")
                .appendPath(normalizedType).appendPath(id).build();
        Intent intent = new Intent(Intent.ACTION_VIEW, uri);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        String pkg = resolvePackage(pm);
        if (pkg != null) intent.setPackage(pkg);
        return intent;
    }

    static Intent resumeIntent(PackageManager pm, NuvioProgress.Item item) {
        Intent intent = detailIntent(pm, item.type, item.id);
        intent.putExtra("contentId", item.id);
        intent.putExtra("contentType", "series".equals(item.type) ? "series" : "movie");
        intent.putExtra("launchMode", "stream");
        intent.putExtra("videoId", item.video.isEmpty() ? item.id : item.video);
        intent.putExtra("name", item.name);
        if (!item.poster.isEmpty()) intent.putExtra("poster", item.poster);
        if (item.season > 0) intent.putExtra("season", item.season);
        if (item.episode > 0) intent.putExtra("episode", item.episode);
        return intent;
    }
}
