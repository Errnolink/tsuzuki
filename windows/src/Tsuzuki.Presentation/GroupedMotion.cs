namespace Tsuzuki.Presentation;

public enum ListChangeKind
{
    GroupInsert,
    GroupRemove,
    GroupMove,
    ItemAdd,
    ItemRemove,
    ItemMove,
}

public readonly record struct ListChange(ListChangeKind Kind, string GroupKey, string ItemSignature, int Index, int FromIndex);

public sealed record GroupSnapshot<T>(string Key, IReadOnlyList<T> Items);

public static class GroupedMotion
{
    public static IReadOnlyList<ListChange> Patch<T>(
        IReadOnlyList<GroupSnapshot<T>> current,
        IReadOnlyList<GroupSnapshot<T>> next,
        Func<T, string> signature)
    {
        var changes = new List<ListChange>();
        var working = current.Select(g => new Working<T>(g.Key, g.Items.ToList())).ToList();
        var nextByKey = next.Select((g, i) => (g, i)).ToDictionary(pair => pair.g.Key, pair => (pair.g, pair.i));
        var currentByKey = current.Select((g, i) => (g, i)).ToDictionary(pair => pair.g.Key, pair => (pair.g, pair.i));

        for (var i = working.Count - 1; i >= 0; i--)
        {
            if (!nextByKey.ContainsKey(working[i].Key))
            {
                changes.Add(new ListChange(ListChangeKind.GroupRemove, working[i].Key, string.Empty, i, i));
                working.RemoveAt(i);
            }
        }
        foreach (var (g, target) in next.Select((g, i) => (g, i)))
        {
            if (!currentByKey.ContainsKey(g.Key))
            {
                var index = Math.Min(target, working.Count);
                changes.Add(new ListChange(ListChangeKind.GroupInsert, g.Key, string.Empty, index, index));
                working.Insert(index, new Working<T>(g.Key, []));
            }
        }
        for (var i = 0; i < next.Count && i < working.Count; i++)
        {
            if (working[i].Key != next[i].Key)
            {
                var from = working.FindIndex(w => w.Key == next[i].Key);
                changes.Add(new ListChange(ListChangeKind.GroupMove, next[i].Key, string.Empty, i, from));
                var moved = working[from];
                working.RemoveAt(from);
                working.Insert(i, moved);
            }
        }

        for (var gi = 0; gi < next.Count && gi < working.Count; gi++)
        {
            var target = next[gi];
            var live = working[gi];
            var remaining = target.Items.Select(signature).ToList();
            for (var i = live.Items.Count - 1; i >= 0; i--)
            {
                var sig = signature(live.Items[i]);
                var match = remaining.IndexOf(sig);
                if (match < 0)
                {
                    changes.Add(new ListChange(ListChangeKind.ItemRemove, live.Key, sig, i, i));
                    live.Items.RemoveAt(i);
                }
                else
                {
                    remaining.RemoveAt(match);
                }
            }
            for (var i = 0; i < target.Items.Count; i++)
            {
                var sig = signature(target.Items[i]);
                if (i >= live.Items.Count || signature(live.Items[i]) != sig)
                {
                    var hasMatch = live.Items.Any(item => signature(item) == sig);
                    if (!hasMatch)
                    {
                        changes.Add(new ListChange(ListChangeKind.ItemAdd, live.Key, sig, i, i));
                        live.Items.Insert(Math.Min(i, live.Items.Count), target.Items[i]);
                    }
                }
            }
            for (var i = 0; i < target.Items.Count && i < live.Items.Count; i++)
            {
                var wanted = signature(target.Items[i]);
                if (signature(live.Items[i]) == wanted)
                {
                    continue;
                }
                var from = -1;
                for (var j = i + 1; j < live.Items.Count; j++)
                {
                    if (signature(live.Items[j]) == wanted)
                    {
                        from = j;
                        break;
                    }
                }
                if (from < 0)
                {
                    continue;
                }
                changes.Add(new ListChange(ListChangeKind.ItemMove, live.Key, wanted, i, from));
                var moved = live.Items[from];
                live.Items.RemoveAt(from);
                live.Items.Insert(i, moved);
            }
        }
        return changes;
    }

    private sealed class Working<T>(string key, List<T> items)
    {
        public string Key { get; } = key;

        public List<T> Items { get; } = items;
    }
}
