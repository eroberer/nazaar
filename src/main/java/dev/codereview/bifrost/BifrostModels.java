package dev.codereview.bifrost;

import dev.codereview.ConnectionSettings;
import java.util.List;
import org.springframework.stereotype.Component;

/** Lists the models that the user can choose from. */
@Component
public class BifrostModels {

    public List<String> list(ConnectionSettings settings) {
        return new BifrostClient(settings, BifrostClient.SHORT).models();
    }
}
