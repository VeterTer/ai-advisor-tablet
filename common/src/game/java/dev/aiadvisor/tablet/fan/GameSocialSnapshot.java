package dev.aiadvisor.tablet.fan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

/** Samples only loaded entities, on the server thread, when world context is explicitly enabled. */
public final class GameSocialSnapshot {
    private static final double RANGE=12.0,RANGE_SQ=RANGE*RANGE;
    private static final TagKey<EntityType<?>> FEMALE=TagKey.create(Registries.ENTITY_TYPE,
        ResourceLocation.tryParse("ai_advisor_tablet:female"));
    private static final TagKey<EntityType<?>> MALE=TagKey.create(Registries.ENTITY_TYPE,
        ResourceLocation.tryParse("ai_advisor_tablet:male"));
    private GameSocialSnapshot(){}

    public static String capture(ServerPlayer holder){
        long clock=Math.floorMod(holder.serverLevel().getDayTime(),24000L);
        String sky=holder.serverLevel().dimensionType().hasSkyLight()
            ?((clock>=12500 && clock<23500)?"night":"day")
                + (holder.serverLevel().isRainingAt(holder.blockPosition())?", precipitation at player":"")
            :"no natural sky";
        return social(holder)+" Ambient world: "+sky+"."+FanTaste.held(BuiltInRegistries.ITEM.getKey(holder.getMainHandItem().getItem()).toString(),
            BuiltInRegistries.ITEM.getKey(holder.getOffhandItem().getItem()).toString());
    }

    private static String social(ServerPlayer holder){
        if(holder.server.isDedicatedServer()||holder.server.isPublished()){
            int online=0,visible=0;
            boolean aimed=false;
            for(var other:holder.server.getPlayerList().getPlayers()){
                if(other==holder||other.isSpectator()||!other.isAlive())continue;
                online++;
                if(other.level()!=holder.level()||other.distanceToSqr(holder)>RANGE_SQ
                    ||other.isInvisibleTo(holder)||!holder.hasLineOfSight(other))continue;
                visible++;
                aimed|=focused(holder,other);
            }
            return FanSocialContext.multiplayer(online,visible,aimed);
        }
        var nearby=holder.serverLevel().getEntitiesOfClass(Mob.class,holder.getBoundingBox().inflate(RANGE),
            mob->mob.isAlive()&&!mob.isInvisibleTo(holder)&&mob.distanceToSqr(holder)<=RANGE_SQ);
        var ranked=new ArrayList<>(nearby);
        ranked.sort(Comparator.<Mob>comparingInt(mob->focused(holder,mob)?0:1)
            .thenComparingDouble(mob->mob.distanceToSqr(holder)));
        List<FanSocialContext.SeenMob> visible=new ArrayList<>();
        for(var mob:ranked.stream().limit(24).toList()){
            var tags=mob.getTags();
            var sex=FanSocialContext.classify(tags.contains("aiadvisor.female"),tags.contains("aiadvisor.male"),
                mob.getType().is(FEMALE),mob.getType().is(MALE));
            if(sex==FanSocialContext.Sex.MARKED_MALE||!holder.hasLineOfSight(mob))continue;
            visible.add(new FanSocialContext.SeenMob(BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString(),sex,focused(holder,mob)));
        }
        return FanSocialContext.solo(visible);
    }

    private static boolean focused(ServerPlayer holder,LivingEntity other){
        var delta=other.getEyePosition().subtract(holder.getEyePosition());
        if(delta.lengthSqr()<.0001)return false;
        return holder.getLookAngle().dot(delta.normalize())>=.94;
    }
}
