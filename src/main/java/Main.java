import api.JellyfinClient;
import api.LoginException;
import api.Server;
import api.dto.AuthResponse;
import config.Config;
import config.ConfigManager;
import tui.TerminalApp;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.util.Scanner;

public class Main {
    public static void main(String[] args) throws IOException, InterruptedException {
        // Pictures are drawn in memory only. Otherwise macOS would show a Java icon in the Dock.
        System.setProperty("java.awt.headless", "true");
        ImageIO.setUseCache(false);

        // Newer versions of Java would otherwise claim to have a console when there is none
        System.setProperty("jdk.console", "java.base");

        ConfigManager configManager = new ConfigManager();
        JellyfinClient client = new JellyfinClient();
        Config config = configManager.load();
        // Without a console, such as in a script, the login has to come from standard input
        if (System.console() == null && (config == null || client.checkSession(config) == JellyfinClient.Session.EXPIRED)) {
            config = readLogin(client, configManager);
        }
        new TerminalApp(client, configManager).run(config);
    }

    private static Config readLogin(JellyfinClient client, ConfigManager configManager) throws IOException, InterruptedException {
        Scanner scanner = new Scanner(System.in);
        String[] answers = new String[3];
        String[] questions = {"Username: ", "Password: ", "Server URL: "};
        for (int i = 0; i < questions.length; i++) {
            System.out.print(questions[i]);
            answers[i] = scanner.hasNextLine() ? scanner.nextLine() : "";
        }
        String username = answers[0].trim();
        // The password may be blank: Jellyfin allows accounts without one
        if (username.isEmpty() || answers[2].isBlank()) {
            System.out.println("Username and server URL are required");
            System.exit(1);
        }

        try {
            Server server = client.findServer(answers[2]);
            AuthResponse response = client.auth(username, answers[1], server.url());
            System.out.println("Logged in to " + server.url() + " as " + username);
            Config config = new Config(response.user().id(), username, response.accessToken(), server.url());
            configManager.save(config);
            return config;
        } catch (LoginException e) {
            System.out.println(e.getMessage());
            System.exit(1);
            return null;
        }
    }
}
