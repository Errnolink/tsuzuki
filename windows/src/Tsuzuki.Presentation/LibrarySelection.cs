namespace Tsuzuki.Presentation;

public sealed class LibrarySelection
{
    private readonly HashSet<long> ids = [];
    private long anchor;
    private bool hasAnchor;

    public int Count => ids.Count;
    public bool HasAnchor => hasAnchor;
    public IReadOnlyCollection<long> Ids => ids;

    public bool IsSelected(long id) => ids.Contains(id);

    public bool Toggle(long id)
    {
        if (!ids.Remove(id))
        {
            ids.Add(id);
        }
        anchor = id;
        hasAnchor = true;
        return ids.Contains(id);
    }

    public void SelectRange(IReadOnlyList<long> orderedIds, long targetId)
    {
        var to = IndexOf(orderedIds, targetId);
        if (to < 0)
        {
            return;
        }
        var from = hasAnchor ? IndexOf(orderedIds, anchor) : -1;
        if (from < 0)
        {
            from = to;
        }
        var lo = Math.Min(from, to);
        var hi = Math.Max(from, to);
        for (var i = lo; i <= hi; i++)
        {
            ids.Add(orderedIds[i]);
        }
        anchor = targetId;
        hasAnchor = true;
    }

    public void SelectAll(IReadOnlyList<long> orderedIds)
    {
        foreach (var id in orderedIds)
        {
            ids.Add(id);
        }
        hasAnchor = false;
    }

    public bool Remove(long id) => ids.Remove(id);

    public void Retain(HashSet<long> keep)
    {
        ids.RemoveWhere(id => !keep.Contains(id));
    }

    public void Clear()
    {
        ids.Clear();
        hasAnchor = false;
    }

    private static int IndexOf(IReadOnlyList<long> orderedIds, long id)
    {
        for (var i = 0; i < orderedIds.Count; i++)
        {
            if (orderedIds[i] == id)
            {
                return i;
            }
        }
        return -1;
    }
}
