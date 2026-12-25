using System.Globalization;
using System.Numerics;
using System.Text;

namespace Tsuzuki.Core.Merging.Graph;

public enum JsonKind { Null, Bool, Number, Text, List, Map }

public sealed class JsonTree
{
    private const int DeepestNesting = 256;

    private static readonly List<KeyValuePair<string, JsonTree>> NoEntries = [];
    private static readonly List<JsonTree> NoItems = [];

    public static readonly JsonTree Null = new(JsonKind.Null, "null");
    public static readonly JsonTree True = new(JsonKind.Bool, "true");
    public static readonly JsonTree False = new(JsonKind.Bool, "false");

    private readonly List<KeyValuePair<string, JsonTree>> entries;
    private readonly List<JsonTree> items;

    private JsonTree(JsonKind kind, string scalar)
    {
        Kind = kind;
        Scalar = scalar;
        entries = kind == JsonKind.Map ? [] : NoEntries;
        items = kind == JsonKind.List ? [] : NoItems;
    }

    public JsonKind Kind { get; }
    public string Scalar { get; }
    public IReadOnlyList<JsonTree> Items => items;
    public IReadOnlyList<KeyValuePair<string, JsonTree>> Entries => entries;

    public static JsonTree Of(string text) => new(JsonKind.Text, text);
    public static JsonTree Of(long number) => new(JsonKind.Number, number.ToString(CultureInfo.InvariantCulture));
    public static JsonTree Of(bool value) => value ? True : False;
    public static JsonTree Of(float number) => float.IsFinite(number)
        ? new(JsonKind.Number, number.ToString("R", CultureInfo.InvariantCulture))
        : Of(float.IsNaN(number) ? "NaN" : number > 0 ? "Infinity" : "-Infinity");

    public static JsonTree Map() => new(JsonKind.Map, "");

    public static JsonTree List(IEnumerable<JsonTree> values)
    {
        var tree = new JsonTree(JsonKind.List, "");
        tree.items.AddRange(values);
        return tree;
    }

    public JsonTree? this[string name]
    {
        get
        {
            foreach (var entry in entries)
                if (entry.Key == name) return entry.Value;
            return null;
        }
    }

    public JsonTree Put(string name, JsonTree value)
    {
        var at = entries.FindIndex(entry => entry.Key == name);
        if (Kind != JsonKind.Map) throw new InvalidOperationException("Only an object takes entries.");
        if (at < 0) entries.Add(new(name, value));
        else entries[at] = new(name, value);
        return this;
    }

    public JsonTree PutUnlessEmpty(string name, JsonTree? value) => value is null || value.IsEmpty ? this : Put(name, value);

    public JsonTree Without(string name)
    {
        var tree = Map();
        tree.entries.AddRange(entries.Where(entry => entry.Key != name));
        return tree;
    }

    public bool IsEmpty => Kind switch
    {
        JsonKind.Null => true,
        JsonKind.Bool => ReferenceEquals(this, False),
        JsonKind.Text => Scalar.Length == 0,
        JsonKind.Number => CanonicalNumber(Scalar) == "0",
        JsonKind.List => items.Count == 0,
        _ => entries.Count == 0,
    };

    public bool SameAs(JsonTree? other) => other is not null && Canonical() == other.Canonical();

    public string Canonical()
    {
        var text = new StringBuilder();
        Write(text, true);
        return text.ToString();
    }

    public override string ToString()
    {
        var text = new StringBuilder();
        Write(text, false);
        return text.ToString();
    }

    private void Write(StringBuilder text, bool canonical)
    {
        switch (Kind)
        {
            case JsonKind.Null or JsonKind.Bool:
                text.Append(Scalar);
                break;
            case JsonKind.Number:
                text.Append(canonical ? CanonicalNumber(Scalar) : Scalar);
                break;
            case JsonKind.Text:
                WriteText(text, Scalar);
                break;
            case JsonKind.List:
                text.Append('[');
                for (var i = 0; i < items.Count; i++)
                {
                    if (i > 0) text.Append(',');
                    items[i].Write(text, canonical);
                }
                text.Append(']');
                break;
            default:
                text.Append('{');
                var first = true;
                foreach (var entry in canonical ? Sorted() : entries)
                {
                    if (!first) text.Append(',');
                    first = false;
                    WriteText(text, entry.Key);
                    text.Append(':');
                    entry.Value.Write(text, canonical);
                }
                text.Append('}');
                break;
        }
    }

    private List<KeyValuePair<string, JsonTree>> Sorted()
    {
        var sorted = new List<KeyValuePair<string, JsonTree>>(entries);
        sorted.Sort((left, right) => string.CompareOrdinal(left.Key, right.Key));
        return sorted;
    }

    private static void WriteText(StringBuilder text, string value)
    {
        text.Append('"');
        for (var i = 0; i < value.Length; i++)
        {
            var letter = value[i];
            switch (letter)
            {
                case '"': text.Append("\\\""); break;
                case '\\': text.Append("\\\\"); break;
                case '\n': text.Append("\\n"); break;
                case '\r': text.Append("\\r"); break;
                case '\t': text.Append("\\t"); break;
                case '\b': text.Append("\\b"); break;
                case '\f': text.Append("\\f"); break;
                default:
                    if (char.IsHighSurrogate(letter) && i + 1 < value.Length && char.IsLowSurrogate(value[i + 1]))
                        text.Append(letter).Append(value[++i]);
                    else if (letter < ' ' || char.IsSurrogate(letter))
                        text.Append("\\u").Append(((int)letter).ToString("x4", CultureInfo.InvariantCulture));
                    else text.Append(letter);
                    break;
            }
        }
        text.Append('"');
    }

    internal static string CanonicalNumber(string raw)
    {
        if (raw.Length < 19 && raw[^1] is > '0' and <= '9' && raw is not ['0', ..] and not ['-', '0', ..] && raw.AsSpan().IndexOfAny('.', 'e', 'E') < 0) return raw;
        if (raw == "0") return raw;
        var negative = raw[0] == '-';
        var body = negative ? raw[1..] : raw;
        var power = 0L;
        var mark = body.IndexOfAny(['e', 'E']);
        if (mark >= 0)
        {
            power = long.Parse(body.AsSpan(mark + 1), NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture);
            body = body[..mark];
        }
        var point = body.IndexOf('.');
        if (point >= 0)
        {
            power -= body.Length - point - 1;
            body = body.Remove(point, 1);
        }
        body = body.TrimStart('0');
        if (body.Length == 0) return "0";
        var digits = body.TrimEnd('0');
        power += body.Length - digits.Length;
        return (negative ? "-" : "") + digits + (power == 0 ? "" : "e" + power.ToString(CultureInfo.InvariantCulture));
    }

    public long AsLong()
    {
        if (Kind != JsonKind.Number) throw new FormatException("A whole number is missing.");
        if (long.TryParse(Scalar, NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out var plain)) return plain;
        var parts = CanonicalNumber(Scalar).Split('e');
        var power = parts.Length > 1 ? BigInteger.Parse(parts[1], CultureInfo.InvariantCulture) : BigInteger.Zero;
        if (power.Sign < 0 || power > 19) throw new FormatException("The number is not a whole 64-bit number.");
        var value = BigInteger.Parse(parts[0], CultureInfo.InvariantCulture) * BigInteger.Pow(10, (int)power);
        if (value < long.MinValue || value > long.MaxValue) throw new FormatException("The number is not a whole 64-bit number.");
        return (long)value;
    }

    public float AsFloat() => Kind switch
    {
        JsonKind.Number => float.Parse(Scalar, NumberStyles.Float, CultureInfo.InvariantCulture),
        JsonKind.Text when Scalar == "NaN" => float.NaN,
        JsonKind.Text when Scalar == "Infinity" => float.PositiveInfinity,
        JsonKind.Text when Scalar == "-Infinity" => float.NegativeInfinity,
        _ => throw new FormatException("A number is missing."),
    };

    public bool AsBool() => Kind == JsonKind.Bool ? ReferenceEquals(this, True) : throw new FormatException("A yes or no is missing.");

    public string AsText()
    {
        if (Kind != JsonKind.Text) throw new FormatException("A text is missing.");
        for (var i = 0; i < Scalar.Length; i++)
        {
            if (!char.IsSurrogate(Scalar[i])) continue;
            if (i + 1 >= Scalar.Length || !char.IsSurrogatePair(Scalar[i], Scalar[i + 1])) throw new FormatException("The text is not valid Unicode.");
            i++;
        }
        return Scalar;
    }

    public IReadOnlyList<JsonTree> AsList() => Kind == JsonKind.List ? items : throw new FormatException("A list is missing.");
    public JsonTree AsMap() => Kind == JsonKind.Map ? this : throw new FormatException("An object is missing.");

    public static JsonTree Parse(string text)
    {
        var at = 0;
        var tree = ReadValue(text, ref at, 0);
        SkipSpace(text, ref at);
        return at == text.Length ? tree : throw new FormatException("There is text after the JSON value.");
    }

    public static JsonTree? TryParse(string text)
    {
        try
        {
            return Parse(text);
        }
        catch (FormatException)
        {
            return null;
        }
    }

    private static void SkipSpace(string text, ref int at)
    {
        while (at < text.Length && text[at] is ' ' or '\t' or '\r' or '\n') at++;
    }

    private static JsonTree ReadValue(string text, ref int at, int depth)
    {
        if (depth > DeepestNesting) throw new FormatException("The JSON is nested too deeply.");
        SkipSpace(text, ref at);
        if (at >= text.Length) throw new FormatException("The JSON ends too early.");
        switch (text[at])
        {
            case '{':
            {
                var map = Map();
                at++;
                SkipSpace(text, ref at);
                if (Take(text, ref at, '}')) return map;
                var places = new Dictionary<string, int>(StringComparer.Ordinal);
                while (true)
                {
                    SkipSpace(text, ref at);
                    var name = ReadText(text, ref at);
                    SkipSpace(text, ref at);
                    Need(text, ref at, ':');
                    var value = ReadValue(text, ref at, depth + 1);
                    if (places.TryAdd(name, map.entries.Count)) map.entries.Add(new(name, value));
                    else map.entries[places[name]] = new(name, value);
                    SkipSpace(text, ref at);
                    if (Take(text, ref at, '}')) return map;
                    Need(text, ref at, ',');
                }
            }
            case '[':
            {
                var list = new JsonTree(JsonKind.List, "");
                at++;
                SkipSpace(text, ref at);
                if (Take(text, ref at, ']')) return list;
                while (true)
                {
                    list.items.Add(ReadValue(text, ref at, depth + 1));
                    SkipSpace(text, ref at);
                    if (Take(text, ref at, ']')) return list;
                    Need(text, ref at, ',');
                }
            }
            case '"':
                return Of(ReadText(text, ref at));
            case 't':
                return Word(text, ref at, True);
            case 'f':
                return Word(text, ref at, False);
            case 'n':
                return Word(text, ref at, Null);
            default:
                return ReadNumber(text, ref at);
        }
    }

    private static bool Take(string text, ref int at, char letter)
    {
        if (at >= text.Length || text[at] != letter) return false;
        at++;
        return true;
    }

    private static void Need(string text, ref int at, char letter)
    {
        if (!Take(text, ref at, letter)) throw new FormatException($"The JSON needs '{letter}'.");
    }

    private static JsonTree Word(string text, ref int at, JsonTree word)
    {
        if (string.CompareOrdinal(text, at, word.Scalar, 0, word.Scalar.Length) != 0) throw new FormatException("The JSON holds an unknown word.");
        at += word.Scalar.Length;
        return word;
    }

    private static JsonTree ReadNumber(string text, ref int at)
    {
        var start = at;
        Take(text, ref at, '-');
        var whole = Digits(text, ref at);
        if (whole == 0 || (whole > 1 && text[at - whole] == '0')) throw new FormatException("The JSON holds a bad number.");
        if (Take(text, ref at, '.') && Digits(text, ref at) == 0) throw new FormatException("The JSON holds a bad number.");
        if (at < text.Length && text[at] is 'e' or 'E')
        {
            at++;
            if (at < text.Length && text[at] is '+' or '-') at++;
            var power = Digits(text, ref at);
            if (power is 0 or > 9) throw new FormatException("The JSON holds a bad number.");
        }
        return new JsonTree(JsonKind.Number, text[start..at]);
    }

    private static int Digits(string text, ref int at)
    {
        var start = at;
        while (at < text.Length && char.IsAsciiDigit(text[at])) at++;
        return at - start;
    }

    private static string ReadText(string text, ref int at)
    {
        Need(text, ref at, '"');
        var value = new StringBuilder();
        while (true)
        {
            if (at >= text.Length) throw new FormatException("A JSON text has no end.");
            var letter = text[at++];
            if (letter == '"') return value.ToString();
            if (letter < ' ') throw new FormatException("A JSON text holds a bare control character.");
            if (letter != '\\')
            {
                value.Append(letter);
                continue;
            }
            if (at >= text.Length) throw new FormatException("A JSON text has no end.");
            switch (text[at++])
            {
                case '"': value.Append('"'); break;
                case '\\': value.Append('\\'); break;
                case '/': value.Append('/'); break;
                case 'b': value.Append('\b'); break;
                case 'f': value.Append('\f'); break;
                case 'n': value.Append('\n'); break;
                case 'r': value.Append('\r'); break;
                case 't': value.Append('\t'); break;
                case 'u' when at + 4 <= text.Length && ushort.TryParse(text.AsSpan(at, 4), NumberStyles.AllowHexSpecifier, CultureInfo.InvariantCulture, out var code):
                    value.Append((char)code);
                    at += 4;
                    break;
                default: throw new FormatException("A JSON text holds a bad escape.");
            }
        }
    }
}
