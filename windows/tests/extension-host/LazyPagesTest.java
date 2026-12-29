package tsuzuki.host;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import eu.kanade.tachiyomi.source.CatalogueSource;
import eu.kanade.tachiyomi.source.model.Page;
import eu.kanade.tachiyomi.source.model.SChapter;
import eu.kanade.tachiyomi.source.online.HttpSource;
import java.util.List;
import java.util.Map;
import kotlin.coroutines.Continuation;

public final class LazyPagesTest {
    private static final class Site extends HttpSource {
        public String getBaseUrl() { return "https://example.test"; }
        public String getLang() { return "en"; }
        public String getName() { return "Site"; }
        public long getId() { return 1; }
        public boolean getSupportsLatest() { return false; }

        public Object getPageList(SChapter chapter, Continuation<? super List<? extends Page>> continuation) {
            return List.of(new Page(0, "/one", null, null), new Page(1, "/two", "", null), new Page(2, "", "/direct", null));
        }

        public Object getImageUrl(Page page, Continuation<? super String> continuation) {
            throw new IllegalStateException("Resolving " + page.getIndex() + ":" + page.getUrl());
        }
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        var extensions = new Extensions(".");
        var sources = Extensions.class.getDeclaredField("sources");
        sources.setAccessible(true);
        ((Map<Long, CatalogueSource>) sources.get(extensions)).put(1L, new Site());
        var request = new JSONObject().fluentPut("source", "1").fluentPut("url", "/chapter");
        var pages = (JSONArray) extensions.call("pages", request);
        if (pages.size() != 3 || !"/direct".equals(pages.getJSONObject(2).getString("imageUrl"))) {
            throw new AssertionError("Page list lost a direct image");
        }
        var page = pages.getJSONObject(1);
        request.fluentPut("pageUrl", page.getString("url")).fluentPut("index", page.getIntValue("index"))
            .fluentPut("url", page.getString("imageUrl")).fluentPut("out", "two.jpg");
        try {
            extensions.call("image", request);
            throw new AssertionError("Missing image resolution");
        } catch (IllegalStateException expected) {
            if (!"Resolving 1:/two".equals(expected.getMessage())) throw expected;
        }
        System.out.println("LazyPagesTest passed");
    }
}
