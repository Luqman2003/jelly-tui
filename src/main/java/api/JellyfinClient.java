package api;

import api.dto.AuthRequest;
import api.dto.AuthResponse;
import api.dto.ItemsResponse;
import api.dto.MediaItem;
import api.dto.PlaybackReport;
import com.fasterxml.jackson.databind.ObjectMapper;
import config.Config;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

public class JellyfinClient {

     private final UUID uuid = UUID.randomUUID();
     private final HttpClient client = HttpClient.newBuilder()
             .connectTimeout(Duration.ofSeconds(10))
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

     public AuthResponse auth(String username, String password, String serverUrl) throws IOException, InterruptedException {
          while (serverUrl.endsWith("/")) {
               serverUrl = serverUrl.substring(0, serverUrl.length() - 1);
          }
          AuthRequest credentials = new AuthRequest(username, password);
          try {
               HttpRequest req = HttpRequest.newBuilder()
                       .uri(URI.create(serverUrl + "/Users/AuthenticateByName"))
                       .header("Accept", "application/json")
                       .header("Content-Type", "application/json")
                       .header("Authorization", generateAuthHeader())
                       .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(credentials)))
                       .timeout(Duration.ofSeconds(30))
                       .build();
               HttpResponse<String> response = client.send(req, HttpResponse.BodyHandlers.ofString());
               int statusCode = response.statusCode();
               if (statusCode >= 200 && statusCode < 300) {
                    AuthResponse auth = mapper.readValue(response.body(), AuthResponse.class);
                    this.accessToken = auth.accessToken();
                    this.userId = auth.user().id();
                    this.serverUrl = serverUrl;
                    return auth;
               }
          } catch (java.net.ConnectException | java.net.UnknownHostException | java.net.http.HttpConnectTimeoutException e) {
               System.out.println("Could not reach server at " + serverUrl + ". Check the server URL and your network connection.");
          } catch (Exception e) {
               // TODO: implement better logging
               e.printStackTrace();
          }
          return null;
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

     public boolean healthCheck(String serverUrl, String accessToken) {
          // point of this function is to check if the config stored on disk is fine
          try {
               HttpRequest req = HttpRequest.newBuilder()
                       .uri(URI.create(serverUrl + "/Users/Me")) // server url passed in from client, not this object's field
                       .header("Accept", "application/json")
                       .header("X-Emby-Token", accessToken) // access token from client, not this object's field
                       .GET()
                       .timeout(Duration.ofSeconds(30))
                       .build();

               HttpResponse<String> response = client.send(req, HttpResponse.BodyHandlers.ofString());
               int statusCode = response.statusCode();
               if (statusCode >= 200 && statusCode < 300) {
                    return true;
               }
          } catch (Exception e) {
               e.printStackTrace();
          }
          return false;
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
