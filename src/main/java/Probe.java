import okhttp3.*;
import org.schabi.newpipe.extractor.*;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.stream.*;
import java.util.*;

public class Probe {
  static final String DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0";
  static OkHttpClient client = new OkHttpClient.Builder().followRedirects(true).build();

  static class D extends Downloader {
    public Response execute(Request r) throws java.io.IOException {
      RequestBody b = r.dataToSend() != null ? RequestBody.create(r.dataToSend()) : (r.httpMethod().equals("POST") ? RequestBody.create(new byte[0]) : null);
      okhttp3.Request.Builder rb = new okhttp3.Request.Builder().url(r.url()).method(r.httpMethod(), b).header("User-Agent", DESKTOP);
      r.headers().forEach((k, v) -> { rb.removeHeader(k); v.forEach(x -> rb.addHeader(k, x)); });
      try (okhttp3.Response res = client.newCall(rb.build()).execute()) {
        return new Response(res.code(), res.message(), res.headers().toMultimap(), res.body() != null ? res.body().string() : null, res.request().url().toString());
      }
    }
  }

  static String vision() {
    try { return (String) Class.forName("org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper").getMethod("getVisionOsUserAgent", org.schabi.newpipe.extractor.localization.Localization.class).invoke(null, (Object) null); }
    catch (Exception e) { return "ERR " + e; }
  }

  static void tryReq(String name, String url, String method, String ua, String range, boolean web) {
    try {
      okhttp3.Request.Builder rb = new okhttp3.Request.Builder().url(url).header("User-Agent", ua);
      if (range != null) rb.header("Range", range);
      if (web) rb.header("Origin", "https://www.youtube.com").header("Referer", "https://www.youtube.com");
      rb.header("TE", "trailers");
      if (method.equals("POST")) rb.post(RequestBody.create(new byte[]{0x78, 0})); else rb.get();
      try (okhttp3.Response res = client.newCall(rb.build()).execute()) {
        byte[] first = res.body() != null ? res.body().source().readByteArray(Math.min(16, Math.max(0, res.body().contentLength() < 0 ? 16 : res.body().contentLength()))) : new byte[0];
        System.out.println(name + " -> " + res.code() + " type=" + res.header("Content-Type") + " len=" + res.header("Content-Length") + " first=" + Arrays.toString(Arrays.copyOf(first, Math.min(8, first.length))));
      }
    } catch (Exception e) { System.out.println(name + " -> EXC " + e); }
  }

  public static void main(String[] a) throws Exception {
    NewPipe.init(new D());
    System.out.println("visionUA=" + vision());
    for (String vid : new String[]{"https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://music.youtube.com/watch?v=kXYiU_JCYtU"}) {
      System.out.println("==== " + vid);
      try {
        StreamInfo info = StreamInfo.getInfo(ServiceList.YouTube, vid.replace("music.youtube.com", "www.youtube.com"));
        System.out.println("title=" + info.getName() + " audio=" + info.getAudioStreams().size() + " video=" + info.getVideoStreams().size() + " hls=" + info.getHlsUrl() + " dash=" + info.getDashMpdUrl());
        for (AudioStream s : info.getAudioStreams()) System.out.println("  audio itag=" + s.getItag() + " fmt=" + s.getFormat() + " br=" + s.getAverageBitrate() + " dm=" + s.getDeliveryMethod() + " isUrl=" + s.isUrl() + " track=" + s.getAudioTrackType());
        AudioStream s = info.getAudioStreams().stream().filter(x -> x.isUrl()).findFirst().orElse(null);
        if (s == null) { System.out.println("no url stream"); continue; }
        String u = s.getContent();
        HttpUrl hu = HttpUrl.parse(u);
        System.out.println("host=" + hu.host() + " path=" + hu.encodedPath() + " c=" + hu.queryParameter("c") + " params=" + hu.queryParameterNames());
        String vis = vision();
        tryReq("GET desktop", u, "GET", DESKTOP, null, false);
        tryReq("GET vision", u, "GET", vis, null, false);
        tryReq("GET vision Range0-", u, "GET", vis, "bytes=0-", false);
        tryReq("POST desktop", u, "POST", DESKTOP, null, false);
        tryReq("POST vision", u, "POST", vis, null, false);
        tryReq("POST vision rn", u + "&rn=0", "POST", vis, null, false);
        tryReq("POST vision rn Range0-", u + "&rn=1", "POST", vis, "bytes=0-", false);
        tryReq("POST vision rn range=0-99999", u + "&rn=2&range=0-99999", "POST", vis, null, false);
        tryReq("GET vision rn range=0-99999", u + "&rn=3&range=0-99999", "GET", vis, null, false);
        tryReq("POST desktop rn range=0-99999", u + "&rn=4&range=0-99999", "POST", DESKTOP, null, false);
      } catch (Exception e) { System.out.println("EXTRACT FAIL " + e); e.printStackTrace(System.out); }
    }
  }
}
