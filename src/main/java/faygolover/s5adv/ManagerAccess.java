package faygolover.s5adv;

import net.minecraft.advancements.AdvancementList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootDataManager;

import java.util.Set;

/** Доступ к закрытым полям {@code ServerAdvancementManager} (реализует миксин). */
public interface ManagerAccess {
    AdvancementList s5adv$list();
    LootDataManager s5adv$lootData();

    /** id достижений, которые в этот менеджер положили мы. Остальные {@code s5:*} — чужие. Пусто — наших ещё нет. */
    Set<ResourceLocation> s5adv$owned();

    /** Подменить список целиком и запомнить, какие id в нём наши. */
    void s5adv$replace(AdvancementList list, Set<ResourceLocation> owned);
}
