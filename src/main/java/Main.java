import api.JellyfinClient;
import api.dto.AuthResponse;
import api.dto.ItemsResponse;
import api.dto.User;
import config.Config;
import config.ConfigManager;
import tui.TerminalApp;

import javax.imageio.ImageIO;
import java.io.Console;
import java.io.IOException;
import java.util.Scanner;

public class Main {
    public static void main(String[] args) throws IOException, InterruptedException {
        // Pictures are drawn in memory only. Otherwise macOS would show a Java icon in the Dock.
        System.setProperty("java.awt.headless", "true");
        ImageIO.setUseCache(false);

        ConfigManager configManager = new ConfigManager();
        JellyfinClient client = new JellyfinClient();

        Config config = configManager.load();

        if (config == null) {
            // we don't have a saved config
            // prompt user to login and enter serverUrl
            // run jellyfinAuth, if successful, persist config to disk
            config = authenticate(client, configManager);

        } else {
            if (!client.healthCheck(config.serverUrl(), config.accessToken())) {
                System.out.println("Session expired, please log in again");
                config = authenticate(client, configManager);
            } else {
                client.loadSession(config);
            }
        }

        // At this point, config is correct under both cases and client is fine
        ItemsResponse library = client.getLibraries();
        if (library == null || library.mediaItems() == null) {
            System.out.println("Failed to load libraries from server. Please check your connection and try again.");
            System.exit(1);
        }
        TerminalApp terminalApp = new TerminalApp(client, config.username());
        terminalApp.run(library);

    }

    private static Config authenticate(JellyfinClient client, ConfigManager configManager) {
        Console console = System.console();
        Config config = null;
        String username;
        String password;
        String serverUrl;

        if (console != null) {
            username = console.readLine("Username: ");
            password = new String(console.readPassword("Password: "));
            serverUrl = console.readLine("Server URL: ");
        } else {
            Scanner scanner = new Scanner(System.in);
            System.out.print("Username: ");
            username = scanner.nextLine();
            System.out.print("Password: ");
            password = scanner.nextLine();
            System.out.print("Server URL: ");
            serverUrl = scanner.nextLine();
        }

        username = username.trim();
        serverUrl = serverUrl.trim();
        while (serverUrl.endsWith("/")) {
            serverUrl = serverUrl.substring(0, serverUrl.length() - 1);
        }

        // The password may be blank: Jellyfin allows accounts without one
        if (username.isEmpty() || serverUrl.isEmpty()) {
            System.out.println("Username and server URL are required");
            System.exit(1);
        }

        if (!serverUrl.matches("(?i)^https?://.*")) {
            serverUrl = "http://" + serverUrl;
            System.out.println("No protocol specified, assuming " + serverUrl);
        }

        try {
            AuthResponse authResponse = client.auth(username, password, serverUrl);
            if (authResponse == null) {
                System.out.println("Login failed. Please verify your username, password, and server URL.");
                System.exit(1);
            }
            // successful jellyfinauth
            // persist config to disk now
            User user = authResponse.user();
            System.out.println("Logged in as " + user.name());
            config = new Config(user.id(), username, authResponse.accessToken(), serverUrl);
            configManager.save(config);
        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
        return config;
    }
}
