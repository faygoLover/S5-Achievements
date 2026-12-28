package faygolover.s5adv.mixin;

import faygolover.s5adv.AdvStore;
import faygolover.s5adv.ManagerAccess;
import net.minecraft.advancements.AdvancementList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.ServerAdvancementManager;
import net.minecraft.world.level.storage.loot.LootDataManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Set;

/**
 * После загрузки достижений датапаков (старт сервера, {@code /reload}) к ним добавляются наши из
 * {@code config/s5adv}. Белые списки других модов (flperf) их не трогают: те фильтруют датапаки раньше.
 */
@Mixin(ServerAdvancementManager.class)
public abstract class ServerAdvancementManagerMixin implements ManagerAccess {
    @Shadow private AdvancementList advancements;
    @Shadow @Final private LootDataManager lootData;
    /** Хранится в менеджере, а не статически: {@code /reload} создаёт новый, а при его сбое остаётся прежний. */
    @Unique private Set<ResourceLocation> s5adv$owned = Set.of();

    @Inject(method = "apply(Ljava/util/Map;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
            at = @At("TAIL"))
    private void s5adv$addOurs(CallbackInfo ci) {
        this.s5adv$owned = Set.of(); // ваниль только что собрала список заново — наших в нём нет
        AdvStore.install(this);
    }

    @Override public AdvancementList s5adv$list() { return this.advancements; }
    @Override public LootDataManager s5adv$lootData() { return this.lootData; }
    @Override public Set<ResourceLocation> s5adv$owned() { return this.s5adv$owned; }

    @Override
    public void s5adv$replace(AdvancementList list, Set<ResourceLocation> owned) {
        this.advancements = list;
        this.s5adv$owned = owned;
    }
}
