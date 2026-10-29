package toomanyagents.screens;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * A live screen record. URLs and their opening thread are local to this computer; saved world records contain
 * only identity and name. An empty URL means the screen is idle and has no browser.
 */
public record Screen(String id, String name, String url, String openedBy) {
    static final Screen BLANK = new Screen("", "", "", "");

    static final Codec<Screen> CODEC = toomanyagents.TooManyAgents.tolerant(RecordCodecBuilder.create(instance -> instance.group(
        Codec.STRING.optionalFieldOf("id", "").forGetter(Screen::id),
        Codec.STRING.optionalFieldOf("name", "").forGetter(Screen::name)
    ).apply(instance, (id, name) -> new Screen(id, name, "", ""))));
}
