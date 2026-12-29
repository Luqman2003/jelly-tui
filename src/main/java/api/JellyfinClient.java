package api;

import api.dto.AuthRequest;
import api.dto.AuthResponse;
import api.dto.ItemsResponse;
import api.dto.MediaItem;
import api.dto.PlaybackReport;
import api.dto.ServerInfo;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import config.Config;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

public class JellyfinClient {

     private static final String INFO_PATH = "/System/Info/Public";

     private final UUID uuid = UUID.randomUUID();
     private final HttpClient client = HttpClient.newBuilder()
             .connectTimeout(Duration.ofSeconds(10))
             .build();
     /** Only for finding a server. Everything else goes to the address the user can see. */
     private final HttpClient redirectingClient = HttpClient.newBuilder()
             .connectTimeout(Duration.ofSeconds(5))
             .followRedirects(HttpClient.Redirect.NORMAL)
             .build();
     private final ObjectMapper mapper;
     private String serverUrl;
     private String accessToken;
     private String userId;

     public JellyfinClient() {
          this.mapper = new ObjectMapper();
     }

     private String generateAuthHeader() {
          return "MediaBrowser Client=\"jellyfin-cli\", Device=\"cli\", DeviceId=\"%s\", Version=\"0.1.0\"".formatted(uuid.toString());
     }

     /**
      * Finds the server that the user means. The address may lack its beginning or its port, redirect
      * somewhere else, or be copied from a browser. Nothing private is sent, so it's safe to try a few.
      */
     public Server findServer(String address) throws LoginException, InterruptedException {
          String base = address.trim().replaceFirst("[?#].*$", "").replaceFirst("/web(/.*)?$", "").replaceFirst("/+$", "");
          List<String> urls = new ArrayList<>();
          if (base.matches("(?i)https?://.*")) {
               urls.add(base);
          } else {
               urls.add("https://" + base);
               urls.add("http://" + base);
               if (!base.contains("/") && !base.matches(".*:\\d+")) urls.add("http://" + base + ":8096");
          }

          List<CompletableFuture<HttpResponse<String>>> answers = new ArrayList<>();
          try {
               for (String url : urls) {
                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create(url + INFO_PATH))
                            .header("Accept", "application/json")
                            .timeout(Duration.ofSeconds(8))
                            .build();
                    answers.add(redirectingClient.sendAsync(req, HttpResponse.BodyHandlers.ofString()));
               }
          } catch (IllegalArgumentException e) {
               throw new LoginException(LoginException.Cause.SERVER, "That isn't a valid server address.");
          }

          String problem = "Couldn't reach " + base + ". Check the address and your connection.";
          for (CompletableFuture<HttpResponse<String>> answer : answers) {
               try {
                    HttpResponse<String> response = answer.get();
                    String url = response.uri().toString();
                    if (response.statusCode() >= 500) {
                         problem = "The server has a problem (error " + response.statusCode() + "). Try again in a moment.";
                         continue;
                    }
                    problem = "There's no Jellyfin server at " + base + ".";
                    if (response.statusCode() != 200 || !url.endsWith(INFO_PATH)) continue;
                    ServerInfo info = mapper.readValue(response.body(), ServerInfo.class);
                    if (info == null || info.version() == null) continue;
                    return new Server(url.substring(0, url.length() - INFO_PATH.length()), info.name(), info.version());
               } catch (ExecutionException e) {
                    if (e.getCause() instanceof SSLException && urls.size() == 1) {
                         problem = "Couldn't make a secure connection to " + base + ". Its certificate may not be trusted.";
                    }
               } catch (IOException e) {
                    // Something else answers here, and not with JSON
               }
          }
          throw new LoginException(LoginException.Cause.SERVER, problem);
     }

     /** Logs in and starts using the server. */
     public AuthResponse auth(String username, String password, String serverUrl) throws LoginException, InterruptedException {
          try {
               HttpRequest req = HttpRequest.newBuilder()
                       .uri(URI.create(serverUrl + "/Users/AuthenticateByName"))
                       .header("Accept", "application/json")
                       .header("Content-Type", "application/json")
                       .header("Authorization", generateAuthHeader())
                       .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(new AuthRequest(username, password))))
                       .timeout(Duration.ofSeconds(30))
                       .build();
               HttpResponse<String> response = client.send(req, HttpResponse.BodyHandlers.ofString());
               int statusCode = response.statusCode();
               if (statusCode == 401) throw new LoginException(LoginException.Cause.CREDENTIALS, "Wrong username or password.");
               if (statusCode == 403) throw new LoginException(LoginException.Cause.CREDENTIALS, "The server doesn't allow this user to log in.");
               if (statusCode < 200 || statusCode >= 300) {
                    throw new LoginException(LoginException.Cause.SERVER, "The server couldn't log you in (error " + statusCode + ").");
               }
               AuthResponse auth = mapper.readValue(response.body(), AuthResponse.class);
               if (auth == null || auth.user() == null || auth.accessToken() == null) {
                    throw new LoginException(LoginException.Cause.SERVER, "The server's answer didn't make sense.");
               }
               this.accessToken = auth.accessToken();
               this.userId = auth.user().id();
               this.serverUrl = serverUrl;
               return auth;
          } catch (JsonProcessingException e) {
               throw new LoginException(LoginException.Cause.SERVER, "The server's answer didn't make sense.");
          } catch (IOException e) {
               throw new LoginException(LoginException.Cause.SERVER, "Couldn't reach the server. Check your connection and try again.");
          }
     }

     public ItemsResponse getLibraries() {
          return fetchItems("/Users/" + this.userId + "/Views");
     }

     public ItemsResponse getItems(String parentId) {
          return fetchItems("/Users/" + this.userId + "/Items?ParentId=" + parentId
                  + "&SortBy=IndexNumber&SortOrder=Ascending&Fields=Overview,Genres,ChildCount");
     }

     /** Every episode of a show, across all its seasons. */
     public ItemsResponse getEpisodes(String seriesId) {
          return fetchItems("/Shows/" + seriesId + "/Episodes?UserId=" + this.userId + "&Fields=Overview");
     }

     /** One item as the server knows it now, or null if it can't be loaded. Quiet about failures, because there's an older copy to use. */
     public MediaItem getItem(String itemId) throws InterruptedException {
          try {
               HttpRequest req = HttpRequest.newBuilder()
                       .uri(URI.create(serverUrl + "/Users/" + this.userId + "/Items/" + itemId))
                       .header("Accept", "application/json")
                       .header("X-Emby-Token", this.accessToken)
                       .GET()
                       .timeout(Duration.ofSeconds(5))
                       .build();
               HttpResponse<String> response = client.send(req, HttpResponse.BodyHandlers.ofString());
               return response.statusCode() == 200 ? mapper.readValue(response.body(), MediaItem.class) : null;
          } catch (IOException e) {
               return null;
          }
     }

     private ItemsResponse fetchItems(String path) {
          if (this.accessToken == null || this.accessToken.isEmpty()) {
               System.out.println("Must call jellyfinAuth() first");
               return null;
          }
          try {
               HttpRequest req = HttpRequest.newBuilder()
                       .uri(URI.create(serverUrl + path))
                       .header("Accept", "application/json")
                       .header("X-Emby-Token", this.accessToken)
                       .GET()
                       .timeout(Duration.ofSeconds(30))
                       .build();

               HttpResponse<String> response = client.send(req, HttpResponse.BodyHandlers.ofString());
               int statusCode = response.statusCode();
               if (statusCode >= 200 && statusCode < 300) {
                    return mapper.readValue(response.body(), ItemsResponse.class);
               }
          } catch (Exception e) {
               // TODO: implement better logging
               e.printStackTrace();
          }
          return null;
     }

     /**
      * Downloads a picture, no wider than maxWidth, in a format such as Jpg or Png. Returns null if there isn't one.
      * Stays quiet about failures, because a missing picture isn't worth interrupting anyone for.
      */
     public byte[] getImage(String itemId, String imageType, String tag, int maxWidth, String format) throws InterruptedException {
          try {
               HttpRequest req = HttpRequest.newBuilder()
                       .uri(URI.create(serverUrl + "/Items/" + itemId + "/Images/" + imageType
                               + "?format=" + format + "&quality=90&maxWidth=" + maxWidth + (tag == null ? "" : "&tag=" + tag)))
                       .header("X-Emby-Token", this.accessToken)
                       .GET()
                       .timeout(Duration.ofSeconds(15))
                       .build();
               HttpResponse<byte[]> response = client.send(req, HttpResponse.BodyHandlers.ofByteArray());
               return response.statusCode() == 200 ? response.body() : null;
          } catch (IOException | IllegalArgumentException e) {
               return null;
          }
     }

     /**
      * Reports where the user is in a video. Quiet about failures, because it happens during playback.
      *
      * @param stage "" when it starts, "/Progress" while it plays, and "/Stopped" when it ends
      */
     public boolean reportPlayback(String stage, PlaybackReport report) throws InterruptedException {
          try {
               HttpRequest req = HttpRequest.newBuilder()
                       .uri(URI.create(serverUrl + "/Sessions/Playing" + stage))
                       .header("Content-Type", "application/json")
                       .header("X-Emby-Token", this.accessToken)
                       .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(report)))
                       .timeout(Duration.ofSeconds(5))
                       .build();
               int statusCode = client.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
               return statusCode >= 200 && statusCode < 300;
          } catch (IOException e) {
               return false;
          }
     }

     /** What came of checking a saved login. */
     public enum Session { VALID, EXPIRED, UNREACHABLE }

     public Session checkSession(Config config) throws InterruptedException {
          try {
               HttpRequest req = HttpRequest.newBuilder()
                       .uri(URI.create(config.serverUrl() + "/Users/Me"))
                       .header("Accept", "application/json")
                       .header("X-Emby-Token", config.accessToken())
                       .GET()
                       .timeout(Duration.ofSeconds(30))
                       .build();
               int statusCode = client.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
               if (statusCode >= 200 && statusCode < 300) return Session.VALID;
               return statusCode == 401 || statusCode == 403 ? Session.EXPIRED : Session.UNREACHABLE;
          } catch (IOException e) {
               return Session.UNREACHABLE;
          } catch (IllegalArgumentException | NullPointerException e) {
               // The saved file is damaged
               return Session.EXPIRED;
          }
     }

     public void loadSession(Config config) {
          this.accessToken = config.accessToken();
          this.serverUrl = config.serverUrl();
          while (this.serverUrl.endsWith("/")) {
               this.serverUrl = this.serverUrl.substring(0, this.serverUrl.length() - 1);
          }
          this.userId = config.userId();
     }

     /** Doesn't include the access token, because everyone on this computer can see the links that programs are started with. */
     public String getStreamUrl(String itemId) {
          return serverUrl + "/Videos/" + itemId + "/stream?static=true";
     }

     /** The HTTP header that a stream has to be requested with. */
     public String getStreamHeader() {
          return "X-Emby-Token: " + accessToken;
     }
}
