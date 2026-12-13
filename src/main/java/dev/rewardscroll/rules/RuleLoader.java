package dev.rewardscroll.rules;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;

/** data/&lt;namespace&gt;/rewardscroll/rules/*.json. One bad file keeps the previous valid rule set. */
public final class RuleLoader extends SimpleJsonResourceReloadListener {
    private static volatile List<String> errors = List.of();

    public RuleLoader() {
        super(new Gson(), "rewardscroll/rules");
    }

    public static List<String> lastErrors() {
        return errors;
    }

    @Override
    protected void apply(Map<ResourceLocation, JsonElement> files, ResourceManager resources, ProfilerFiller profiler) {
        List<Rule> rules = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        Set<ResourceLocation> ids = new HashSet<>();
        new TreeMap<>(files).forEach((file, json) -> {
            try {
                Rule rule = Rule.parse(file, json.getAsJsonObject());
                if (!ids.add(rule.id())) throw new IllegalArgumentException("duplicate rule id " + rule.id());
                rules.add(rule);
            } catch (RuntimeException failure) {
                problems.add("data/" + file.getNamespace() + "/rewardscroll/rules/" + file.getPath() + ".json: " + failure.getMessage());
            }
        });
        errors = List.copyOf(problems);
        if (problems.isEmpty()) {
            RuleEngine.replace(rules);
            LogUtils.getLogger().info("Loaded {} reward rules", rules.size());
        } else {
            problems.forEach(problem -> LogUtils.getLogger().error("Reward rule rejected: {}", problem));
            LogUtils.getLogger().error("Reward rules were not replaced. The previous valid rule set stays active.");
        }
    }
}
