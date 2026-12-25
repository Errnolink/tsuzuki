package tsuzuki.host;

import android.app.Application;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.MultiSelectListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceScreen;
import androidx.preference.TwoStatePreference;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import eu.kanade.tachiyomi.source.CatalogueSource;
import eu.kanade.tachiyomi.source.ConfigurableSource;
import eu.kanade.tachiyomi.source.ConfigurableSourceKt;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import uy.kohesive.injekt.InjektKt;

final class Settings {
    private Settings() {
    }

    static JSONArray describe(CatalogueSource source) {
        JSONArray list = new JSONArray();
        preferences(source).forEach((key, preference) -> {
            JSONObject entry = preference.getVisible() ? describe(preference) : null;
            if (entry != null) {
                list.add(entry.fluentPut("key", key).fluentPut("label", text(preference.getTitle())));
            }
        });
        return list;
    }

    static JSONArray apply(CatalogueSource source, JSONObject changes) {
        JSONArray refused = new JSONArray();
        Map<String, Preference> preferences = preferences(source);
        for (String key : changes.keySet()) {
            Preference preference = preferences.get(key);
            Object value = preference == null ? null : value(preference, changes.getJSONArray(key));
            if (preference == null || !preference.callChangeListener(value)) {
                refused.add(key);
            } else {
                preference.saveNewValue(value);
            }
        }
        return refused;
    }

    private static Map<String, Preference> preferences(CatalogueSource source) {
        Map<String, Preference> keyed = new LinkedHashMap<>();
        if (!(source instanceof ConfigurableSource configurable)) {
            return keyed;
        }
        Application context = InjektKt.getInjekt().getInstance(Application.class);
        PreferenceScreen screen = new PreferenceScreen(context);
        screen.setSharedPreferences(ConfigurableSourceKt.sourcePreferences(configurable));
        configurable.setupPreferenceScreen(screen);
        List<Preference> preferences = screen.getPreferences();
        for (int i = 0; i < preferences.size(); i++) {
            Preference preference = preferences.get(i);
            String key = preference.getKey();
            keyed.put(key == null || keyed.containsKey(key) ? key + "#" + i : key, preference);
        }
        return keyed;
    }

    private static JSONObject describe(Preference preference) {
        Object current = preference.getCurrentValue();
        JSONArray chosen = new JSONArray();
        if (preference instanceof TwoStatePreference) {
            chosen.add(String.valueOf(Boolean.TRUE.equals(current)));
            return entry("toggle", new JSONArray(), chosen, text(preference.getSummary()));
        }
        if (preference instanceof ListPreference list) {
            String value = current == null ? "" : current.toString();
            chosen.add(value);
            int index = list.findIndexOfValue(value);
            String label = index < 0 ? "" : text(list.getEntries()[index]);
            return entry("select", options(list.getEntries(), list.getEntryValues()), chosen, text(preference.getSummary()).replace("%s", label));
        }
        if (preference instanceof MultiSelectListPreference multi) {
            if (current instanceof Set<?> values) {
                chosen.addAll(values);
            }
            return entry("multi", options(multi.getEntries(), multi.getEntryValues()), chosen, text(preference.getSummary()));
        }
        if (preference instanceof EditTextPreference) {
            chosen.add(current == null ? "" : current.toString());
            return entry("text", new JSONArray(), chosen, text(preference.getSummary()));
        }
        return null;
    }

    private static Object value(Preference preference, JSONArray chosen) {
        if (preference instanceof TwoStatePreference) {
            return Boolean.valueOf(chosen.getString(0));
        }
        if (preference instanceof MultiSelectListPreference) {
            return new LinkedHashSet<>(chosen.toJavaList(String.class));
        }
        return chosen.getString(0);
    }

    private static JSONObject entry(String kind, JSONArray options, JSONArray chosen, String summary) {
        return new JSONObject().fluentPut("kind", kind).fluentPut("options", options).fluentPut("chosen", chosen).fluentPut("summary", summary);
    }

    private static JSONArray options(CharSequence[] labels, CharSequence[] values) {
        JSONArray list = new JSONArray();
        for (int i = 0; i < Math.min(labels.length, values.length); i++) {
            list.add(new JSONObject().fluentPut("label", text(labels[i])).fluentPut("value", text(values[i])));
        }
        return list;
    }

    private static String text(CharSequence value) {
        return value == null ? "" : value.toString();
    }
}
