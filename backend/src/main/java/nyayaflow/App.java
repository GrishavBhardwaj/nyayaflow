package nyayaflow;

import java.nio.file.Path;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class App {
    @ConfigurationProperties("nyaya")
    public record Settings(Path filesDir, Path jobsDir, Path promptsDir, Path modelDir, String fileKey, String demoPassword, int maxPages) {}

    static void main(String[] args) {
        SpringApplication.run(App.class, args);
    }
}
