package tsuzuki.host;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import eu.kanade.tachiyomi.source.model.Filter;
import eu.kanade.tachiyomi.source.model.FilterList;
import java.util.List;

final class Filters {
    private Filters() {
    }

    static JSONArray describe(FilterList filters) {
        JSONArray specs = new JSONArray();
        describe(filters, "", specs);
        return specs;
    }

    private static void describe(List<?> filters, String prefix, JSONArray specs) {
        for (int i = 0; i < filters.size(); i++) {
            String key = prefix + i;
            Object item = filters.get(i);
            if (item instanceof Filter.Select<?> select) {
                specs.add(spec(key, select.getName(), "select", numbered(select.getDisplayValues()), List.of(String.valueOf(select.getState()))));
            } else if (item instanceof Filter.Sort sort) {
                specs.add(spec(key, sort.getName(), "select", orders(sort), sort.getState() == null ? List.of("") : List.of(order(sort.getState().getIndex(), sort.getState().getAscending()))));
            } else if (item instanceof Filter.Text text) {
                specs.add(spec(key, text.getName(), "text", new JSONArray(), text.getState().isEmpty() ? List.of() : List.of(text.getState())));
            } else if (item instanceof Filter.CheckBox box) {
                specs.add(spec(key, box.getName(), "select", numbered(List.of("Off", "On")), List.of(box.getState() ? "1" : "0")));
            } else if (item instanceof Filter.TriState tri) {
                specs.add(spec(key, tri.getName(), "select", numbered(List.of("Any", "Include", "Exclude")), List.of(String.valueOf(tri.getState()))));
            } else if (item instanceof Filter.Group<?> group) {
                List<?> children = group.getState();
                if (all(children, Filter.CheckBox.class)) {
                    specs.add(spec(key, group.getName(), "multi", names(children), checked(children)));
                } else if (all(children, Filter.TriState.class)) {
                    specs.add(spec(key, group.getName(), "tri", names(children), checked(children)));
                } else {
                    describe(children, key + ".", specs);
                }
            }
        }
    }

    static void apply(FilterList filters, JSONObject chosen) {
        if (chosen != null) {
            apply(filters, "", chosen);
        }
    }

    private static void apply(List<?> filters, String prefix, JSONObject chosen) {
        for (int i = 0; i < filters.size(); i++) {
            String key = prefix + i;
            Object item = filters.get(i);
            JSONArray values = chosen.getJSONArray(key);
            JSONArray excluded = chosen.getJSONArray(key + "!");
            String first = values == null || values.isEmpty() ? "" : values.getString(0);
            if (item instanceof Filter.Group<?> group) {
                List<?> children = group.getState();
                if (all(children, Filter.CheckBox.class) || all(children, Filter.TriState.class)) {
                    check(children, values, excluded);
                } else {
                    apply(children, key + ".", chosen);
                }
            } else if (values == null) {
                continue;
            } else if (item instanceof Filter.CheckBox box) {
                box.setState(first.equals("1"));
            } else if (item instanceof Filter.TriState tri) {
                tri.setState(first.isEmpty() ? Filter.TriState.STATE_IGNORE : Integer.parseInt(first));
            } else if (item instanceof Filter.Select<?> select) {
                if (!first.isEmpty()) {
                    select.setState(Integer.valueOf(first));
                }
            } else if (item instanceof Filter.Sort sort) {
                sort.setState(first.isEmpty() ? null : new Filter.Sort.Selection(Integer.parseInt(first.substring(1)), first.startsWith("+")));
            } else if (item instanceof Filter.Text text) {
                text.setState(first);
            }
        }
    }

    private static void check(List<?> children, JSONArray included, JSONArray excluded) {
        if (included == null && excluded == null) {
            return;
        }
        for (int i = 0; i < children.size(); i++) {
            String value = String.valueOf(i);
            boolean in = included != null && included.contains(value);
            boolean out = excluded != null && excluded.contains(value);
            if (children.get(i) instanceof Filter.CheckBox box) {
                box.setState(in);
            } else if (children.get(i) instanceof Filter.TriState tri) {
                tri.setState(in ? Filter.TriState.STATE_INCLUDE : out ? Filter.TriState.STATE_EXCLUDE : Filter.TriState.STATE_IGNORE);
            }
        }
    }

    private static boolean all(List<?> children, Class<?> type) {
        return !children.isEmpty() && children.stream().allMatch(type::isInstance);
    }

    private static JSONArray names(List<?> children) {
        return numbered(children.stream().map(child -> ((Filter<?>) child).getName()).toList());
    }

    private static List<String> checked(List<?> children) {
        return java.util.stream.IntStream.range(0, children.size())
            .filter(i -> children.get(i) instanceof Filter.CheckBox box && box.getState()
                || children.get(i) instanceof Filter.TriState tri && tri.getState() == Filter.TriState.STATE_INCLUDE)
            .mapToObj(String::valueOf)
            .toList();
    }

    private static JSONArray numbered(List<String> labels) {
        JSONArray options = new JSONArray();
        for (int i = 0; i < labels.size(); i++) {
            options.add(option(labels.get(i), String.valueOf(i)));
        }
        return options;
    }

    private static JSONArray orders(Filter.Sort sort) {
        JSONArray options = new JSONArray();
        if (sort.getState() == null) {
            options.add(option("Default", ""));
        }
        String[] values = sort.getValues();
        for (int i = 0; i < values.length; i++) {
            options.add(option(values[i] + ", descending", order(i, false)));
            options.add(option(values[i] + ", ascending", order(i, true)));
        }
        return options;
    }

    private static String order(int index, boolean ascending) {
        return (ascending ? "+" : "-") + index;
    }

    private static JSONObject option(String label, String value) {
        return new JSONObject().fluentPut("label", label).fluentPut("value", value);
    }

    private static JSONObject spec(String key, String label, String kind, JSONArray options, List<String> chosen) {
        return new JSONObject().fluentPut("key", key).fluentPut("label", label).fluentPut("kind", kind).fluentPut("options", options).fluentPut("chosen", chosen);
    }
}
