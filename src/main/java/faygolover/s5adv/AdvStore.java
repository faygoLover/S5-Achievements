package faygolover.s5adv;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementList;
import net.minecraft.advancements.TreeNodePosition;
import net.minecraft.advancements.critereon.DeserializationContext;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerAdvancementManager;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.GsonHelper;
import net.minecraft.world.level.storage.loot.LootDataManager;
import net.minecraftforge.common.crafting.ConditionalAdvancement;
import net.minecraftforge.common.crafting.conditions.ICondition;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.registries.ForgeRegistries;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Наши достижения: файлы {@code config/s5adv/**.json} → id {@code s5:<путь без .json>}. Формат — docs/format.md.
 * Всё в одной вкладке: у кого нет родителя (или родитель не из s5) — родитель {@code s5:root}.
 * <p>Загрузка — целиком или никак: файлы разбираются и проверяются в стороне ({@link #stage}), и только исправный
 * набор подменяет список сервера ({@link #commit}). Чужие достижения, в том числе {@code s5:*} из датапаков, сохраняются.
 */
public final class AdvStore {
    private AdvStore() {}

    public static final String NS = "s5";
    public static final ResourceLocation ROOT = new ResourceLocation(NS, "root");
    private static final String ROOT_BACKGROUND = "minecraft:textures/block/gray_concrete.png";
    /** Значок, если предмета из файла (и его {@code s5.icon_fallback}) на сервере нет. */
    private static final String FALLBACK_ICON = "minecraft:book";
    private static final String[] DEFAULTS = {"root", "attempt", "spinning", "radium_coffee", "amogus"};

    /** Флажки из блока {@code "s5"}: всплывашка (только себе), сообщение в общий чат, скрытое. */
    public record Flags(boolean toast, boolean chat, boolean hidden) {}

    /** Итог загрузки: сколько наших достижений в игре, что не так с файлами, заменён ли список сервера. */
    public record Result(int loaded, List<String> errors, boolean applied) {}

    /** Разобранное, но ещё не загруженное достижение. {@code source} — исходный JSON файла, без наших подстановок. */
    private record Node(ResourceLocation parent, Advancement.Builder builder, Flags flags, JsonObject source) {}

    private static volatile Map<ResourceLocation, Flags> flags = Map.of();
    /** Последний загруженный набор файлов: им заполняется новый менеджер ({@code /reload}), если файлы сломали. */
    private static Map<ResourceLocation, JsonObject> lastGood = Map.of();

    public static Path dir() {
        return FMLPaths.CONFIGDIR.get().resolve("s5adv");
    }

    public static Flags flags(ResourceLocation id) {
        return flags.get(id);
    }

    public static Map<ResourceLocation, Flags> all() {
        return flags;
    }

    /** Перечитать только наши достижения и дослать всем, кто онлайн. Датапаки не перезагружаются. */
    public static Result reload(MinecraftServer server) {
        ServerAdvancementManager manager = server.getAdvancements();
        Result r = install((ManagerAccess) manager);
        if (!r.applied()) return r;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            // прогресс — на диск: reload игрока читает его из файла заново и, как после /reload, шлёт полный список
            p.getAdvancements().save();
            p.getAdvancements().reload(manager);
        }
        return r;
    }

    /**
     * Прочитать файлы и, если весь набор исправен, заменить им наши достижения в менеджере. При любой ошибке загруженный
     * набор остаётся как есть. Если в менеджере наших ещё нет (старт сервера, {@code /reload}), оставлять нечего:
     * берётся последний исправный набор, а без него — исправная часть файлов.
     */
    public static synchronized Result install(ManagerAccess manager) {
        ensureDefaults();
        Set<String> errors = new LinkedHashSet<>();
        Set<ResourceLocation> owned = manager.s5adv$owned();
        List<Advancement> foreign = manager.s5adv$list().getAllAdvancements().stream()
                .filter(a -> !owned.contains(a.getId())).toList();

        Map<ResourceLocation, JsonObject> files = readFiles(errors);
        Map<ResourceLocation, Node> staged = stage(files, foreign, manager.s5adv$lootData(), errors);
        String outcome = "загружено";
        if (errors.isEmpty()) {
            lastGood = sources(staged);
        } else if (!owned.isEmpty()) {
            return report(new Result(owned.size(), List.copyOf(errors), false), "изменения не применены, действует прежний набор");
        } else if (!lastGood.isEmpty()) {
            staged = stage(lastGood, foreign, manager.s5adv$lootData(), errors);
            outcome = "файлы с ошибками, загружен последний исправный набор";
        } else {
            lastGood = sources(staged);
            outcome = "прежнего набора нет, загружены только исправные файлы";
        }
        if (staged.isEmpty() && !errors.isEmpty()) {
            return report(new Result(0, List.copyOf(errors), false), "исправных файлов нет");
        }
        commit(manager, foreign, staged);
        return report(new Result(staged.size(), List.copyOf(errors), true), outcome);
    }

    private static Result report(Result r, String outcome) {
        if (r.errors().isEmpty()) {
            S5Adv.LOG.info("[s5adv] Достижений: {} — {}", r.loaded(), outcome);
        } else {
            S5Adv.LOG.error("[s5adv] Достижений: {}, ошибок: {} — {}", r.loaded(), r.errors().size(), outcome);
            for (String err : r.errors()) S5Adv.LOG.error("[s5adv] {}", err);
        }
        return r;
    }

    /** Собрать новый список (чужие + наши) в стороне и подменить им список менеджера одним присваиванием. */
    private static void commit(ManagerAccess manager, Collection<Advancement> foreign, Map<ResourceLocation, Node> staged) {
        Map<ResourceLocation, Advancement.Builder> builders = new HashMap<>();
        for (Advancement a : foreign) builders.put(a.getId(), a.deconstruct());
        Map<ResourceLocation, Flags> newFlags = new HashMap<>();
        staged.forEach((id, node) -> {
            builders.put(id, node.builder());
            newFlags.put(id, node.flags());
        });
        AdvancementList list = new AdvancementList();
        list.add(builders);
        for (Advancement root : list.getRoots()) {
            if (root.getDisplay() != null) TreeNodePosition.run(root);
        }
        manager.s5adv$replace(list, Set.copyOf(staged.keySet()));
        flags = Map.copyOf(newFlags);
    }

    private static Map<ResourceLocation, JsonObject> sources(Map<ResourceLocation, Node> staged) {
        Map<ResourceLocation, JsonObject> out = new LinkedHashMap<>();
        staged.forEach((id, node) -> out.put(id, node.source()));
        return out;
    }

    /** Разобрать набор и проверить дерево вместе с чужими достижениями. Возвращает исправную часть, остальное — в errors. */
    private static Map<ResourceLocation, Node> stage(Map<ResourceLocation, JsonObject> sources, Collection<Advancement> foreign,
                                                     LootDataManager lootData, Set<String> errors) {
        Map<ResourceLocation, ResourceLocation> parents = new HashMap<>();
        for (Advancement a : foreign) parents.put(a.getId(), a.getParent() == null ? null : a.getParent().getId());

        Map<ResourceLocation, Node> staged = new LinkedHashMap<>();
        sources.forEach((id, source) -> {
            if (parents.containsKey(id)) {
                errors.add(id + ": такой id уже занят датапаком или другим модом");
                return;
            }
            try {
                Node node = build(id, source, lootData);
                if (node != null) staged.put(id, node);
            } catch (Exception e) {
                errors.add(id + ": " + e.getMessage());
            }
        });
        staged.forEach((id, node) -> parents.put(id, node.parent()));

        // чужие проверяются тоже: удалённый файл мог быть родителем чужого достижения
        for (ResourceLocation id : parents.keySet()) {
            String problem = ancestryProblem(id, parents);
            if (problem == null) continue;
            errors.add(id + ": " + problem);
            staged.remove(id);
        }
        return staged;
    }

    /** Доходит ли цепочка родителей до корня; null — да. */
    private static String ancestryProblem(ResourceLocation id, Map<ResourceLocation, ResourceLocation> parents) {
        Set<ResourceLocation> seen = new HashSet<>();
        for (ResourceLocation at = id; at != null; at = parents.get(at)) {
            if (!parents.containsKey(at)) return "в цепочке родителей нет достижения " + at;
            if (!seen.add(at)) return "цепочка родителей замкнута в кольцо на " + at;
        }
        return null;
    }

    /** Файл → достижение. null — условия Forge ({@code conditions}) не выполнены. */
    private static Node build(ResourceLocation id, JsonObject source, LootDataManager lootData) {
        JsonObject ours = source.has("s5") && source.get("s5").isJsonObject() ? source.getAsJsonObject("s5") : new JsonObject();
        Flags f = new Flags(GsonHelper.getAsBoolean(ours, "toast", true), GsonHelper.getAsBoolean(ours, "chat", false),
                GsonHelper.getAsBoolean(ours, "hidden", false));

        // вариант по условиям выбираем до проверок: проверять надо то, что загрузится
        JsonObject json = ConditionalAdvancement.processConditional(source.deepCopy(), ICondition.IContext.EMPTY);
        if (json == null) return null;
        json.remove("s5");

        ResourceLocation parent = null;
        if (id.equals(ROOT)) {
            json.remove("parent");
        } else {
            parent = json.has("parent") ? ResourceLocation.tryParse(GsonHelper.getAsString(json, "parent")) : null;
            if (parent == null || !parent.getNamespace().equals(NS)) parent = ROOT;
            json.addProperty("parent", parent.toString());
        }

        if (!json.has("display") || !json.get("display").isJsonObject()) throw new IllegalArgumentException("нет блока display");
        JsonObject display = json.getAsJsonObject("display");
        display.addProperty("show_toast", f.toast());
        display.addProperty("announce_to_chat", false); // в чат пишем сами (S5Adv.onEarn): без gamerule announceAdvancements
        display.addProperty("hidden", f.hidden());
        if (id.equals(ROOT)) {
            if (!display.has("background")) display.addProperty("background", ROOT_BACKGROUND);
        } else {
            display.remove("background");
        }
        resolveIcon(id, display, GsonHelper.getAsString(ours, "icon_fallback", FALLBACK_ICON));

        boolean noCriteria = !json.has("criteria") || !json.get("criteria").isJsonObject() || json.getAsJsonObject("criteria").size() == 0;
        if (noCriteria) {
            // только выдача командой или из кода (S5Advancements.grant)
            JsonObject trigger = new JsonObject();
            trigger.addProperty("trigger", "minecraft:impossible");
            JsonObject criteria = new JsonObject();
            criteria.add("s5", trigger);
            json.add("criteria", criteria);
            json.remove("requirements");
        }
        // ваниль пустую группу пропускает, но выполнить её нельзя: достижение не засчитается никогда
        for (JsonElement group : GsonHelper.getAsJsonArray(json, "requirements", new JsonArray())) {
            if (group.isJsonArray() && group.getAsJsonArray().isEmpty()) throw new IllegalArgumentException("пустая группа в requirements");
        }

        Advancement.Builder b = Advancement.Builder.fromJson(json, new DeserializationContext(id, lootData), ICondition.IContext.EMPTY);
        return b == null ? null : new Node(parent, b, f, source);
    }

    /** Предмета значка нет в игре (мод не установлен) — ставим запасной: из-за картинки достижение не теряется. */
    private static void resolveIcon(ResourceLocation id, JsonObject display, String fallback) {
        if (!display.has("icon") || !display.get("icon").isJsonObject()) return; // об ошибке формата скажет ваниль
        JsonObject icon = display.getAsJsonObject("icon");
        if (!icon.has("item")) return;
        String item = GsonHelper.getAsString(icon, "item");
        if (itemExists(item)) return;
        String substitute = itemExists(fallback) ? fallback : FALLBACK_ICON;
        S5Adv.LOG.warn("[s5adv] {}: предмета {} нет, значок — {}", id, item, substitute);
        JsonObject replacement = new JsonObject(); // nbt был для другого предмета
        replacement.addProperty("item", substitute);
        display.add("icon", replacement);
    }

    private static boolean itemExists(String name) {
        ResourceLocation id = ResourceLocation.tryParse(name);
        return id != null && ForgeRegistries.ITEMS.containsKey(id);
    }

    private static Map<ResourceLocation, JsonObject> readFiles(Set<String> errors) {
        Map<ResourceLocation, JsonObject> out = new LinkedHashMap<>();
        Path dir = dir();
        List<Path> files;
        try (Stream<Path> s = Files.walk(dir)) {
            files = s.filter(p -> p.getFileName().toString().endsWith(".json") && !Files.isDirectory(p)).sorted().toList();
        } catch (IOException | UncheckedIOException e) { // вторая — из обхода: не открылась вложенная папка
            errors.add("папка " + dir + " не читается: " + e);
            return out;
        }
        for (Path p : files) {
            String rel = dir.relativize(p).toString().replace('\\', '/');
            String path = rel.substring(0, rel.length() - ".json".length());
            if (!ResourceLocation.isValidPath(path)) {
                errors.add(rel + ": имя файла — только a-z 0-9 _ - . /");
                continue;
            }
            try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
                JsonElement el = JsonParser.parseReader(r);
                if (!el.isJsonObject()) throw new IllegalArgumentException("не объект JSON");
                out.put(new ResourceLocation(NS, path), el.getAsJsonObject());
            } catch (Exception e) {
                errors.add(rel + ": " + e.getMessage());
            }
        }
        return out;
    }

    /**
     * Встроенные достижения кладутся по одному разу (список — в {@code .defaults}): удалённое не возвращается.
     * Корень возвращается всегда — без него нет вкладки.
     */
    private static void ensureDefaults() {
        Path dir = dir();
        Path marker = dir.resolve(".defaults");
        try {
            Files.createDirectories(dir);
            List<String> written = Files.exists(marker) ? new ArrayList<>(Files.readAllLines(marker, StandardCharsets.UTF_8)) : new ArrayList<>();
            boolean changed = false;
            for (String name : DEFAULTS) {
                Path file = dir.resolve(name + ".json");
                if (!Files.exists(file) && (name.equals("root") || !written.contains(name))) {
                    try (InputStream in = AdvStore.class.getResourceAsStream("/s5adv_defaults/" + name + ".json")) {
                        if (in != null) Files.copy(in, file);
                    }
                }
                if (!written.contains(name)) {
                    written.add(name);
                    changed = true;
                }
            }
            if (changed) Files.write(marker, written, StandardCharsets.UTF_8);
        } catch (IOException e) {
            S5Adv.LOG.warn("[s5adv] Не удалось создать {}: {}", dir, e.toString());
        }
    }
}
