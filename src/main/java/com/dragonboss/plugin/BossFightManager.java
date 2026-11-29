package com.dragonboss.plugin;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.DragonFireball;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Warden;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public class BossFightManager implements Listener {

    private static final double MAX_HEALTH = 2500.0;
    private static final int DOMAIN_RADIUS = 100;
    private static final double INFINITY_RADIUS = 10.0;

    private final DragonBossPlugin plugin;
    private final Random random = ThreadLocalRandom.current();

    private EnderDragon boss;
    private BossBar bossBar;

    // State flags
    private boolean spawnedEndermenAt500 = false;
    private boolean triggeredFinaleAt150 = false;
    private boolean convertedIslandToWardenBlocks = false;
    private int infinityUsesRemaining = 2;
    private int frozenTicksRemaining = 0;
    private long lastGravityUseTick = -400;
    private long lastFireRainTick = -200;
    private long lastAlmightyPushTick = -400;
    private long lastInfinityTick = -600;
    private long lastBlockPullTick = -500;
    private long lastWardenTouchDamageTick = 0;

    // Domain expansion & block tracking
    private Location domainCenter;
    private final Set<Location> domainSphereBlocks = new HashSet<>();
    private final Set<Location> wardenFloorBlocks = new HashSet<>();
    private final Map<Location, Material> originalArenaBlocks = new HashMap<>();
    private final List<Entity> spawnedMinions = new ArrayList<>();

    private long currentTick = 0;
    private BukkitTask mainTask;

    public BossFightManager(DragonBossPlugin plugin) {
        this.plugin = plugin;
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    public void startTasks() {
        if (mainTask != null) {
            mainTask.cancel();
        }
        mainTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    }

    public void spawnBoss(Location loc) {
        cleanupAll(false);

        World world = loc.getWorld();
        if (world == null) return;

        EnderDragon dragon = world.spawn(loc, EnderDragon.class, d -> {
            AttributeInstance maxHp = d.getAttribute(Attribute.MAX_HEALTH);
            if (maxHp != null) {
                maxHp.setBaseValue(MAX_HEALTH);
            }
            d.setHealth(MAX_HEALTH);
            d.setPhase(EnderDragon.Phase.CIRCLING);
        });

        this.boss = dragon;
        this.spawnedEndermenAt500 = false;
        this.triggeredFinaleAt150 = false;
        this.convertedIslandToWardenBlocks = false;
        this.infinityUsesRemaining = 2;
        this.frozenTicksRemaining = 0;
        this.domainCenter = loc.clone();

        this.bossBar = Bukkit.createBossBar(
                "§5§lSOVEREIGN DRAGON §7(" + (int) MAX_HEALTH + "/" + (int) MAX_HEALTH + " HP)",
                BarColor.PURPLE,
                BarStyle.SEGMENTED_20
        );
        this.bossBar.setVisible(true);
        for (Player p : world.getPlayers()) {
            this.bossBar.addPlayer(p);
        }

        world.playSound(loc, Sound.ENTITY_ENDER_DRAGON_GROWL, 4.0f, 0.6f);
        world.playSound(loc, Sound.ENTITY_WITHER_SPAWN, 3.0f, 0.7f);
    }

    private void tick() {
        currentTick++;

        if (boss == null || !boss.isValid() || boss.isDead()) {
            if (boss != null && boss.isDead()) {
                cleanupAll(true);
            }
            return;
        }

        World world = boss.getWorld();
        Location dragonLoc = boss.getLocation();
        double hp = boss.getHealth();

        updateBossBar(world, hp);

        // Handle active Infinity freeze (10 seconds = 200 ticks)
        if (frozenTicksRemaining > 0) {
            frozenTicksRemaining--;
            applyInfinityFreeze(world, dragonLoc);
            if (frozenTicksRemaining == 0) {
                world.playSound(dragonLoc, Sound.BLOCK_BEACON_DEACTIVATE, 3.0f, 1.2f);
            }
            return;
        }

        // 2000 - 1100 HP: Gravity Manipulation (Levitation 15s + Feather Falling + Wither 30s losing 0.5 HP/sec)
        if (hp <= 2000.0 && hp >= 1100.0 && currentTick - lastGravityUseTick >= 360) {
            lastGravityUseTick = currentTick;
            castGravityManipulation(world, dragonLoc);
        }

        // 1000+ HP: Dragon Fireball Sky Rain (heavy damage, can kill un-eating player within ~20s)
        if (hp >= 1000.0 && currentTick - lastFireRainTick >= 45) {
            lastFireRainTick = currentTick;
            rainDragonFireballs(world, dragonLoc);
        }

        // <= 500 HP: Spawn 50 Strength III Endermen with Infinite Regen & Infinite Resistance II
        if (hp <= 500.0 && !spawnedEndermenAt500) {
            spawnedEndermenAt500 = true;
            spawnAggressiveEndermen(world, dragonLoc, 50);
        }

        // <= 150 HP: Full heal, purple sky/screech roar, 100-block unbreakable black domain sphere, 3 smaller weak Wardens
        if (hp <= 150.0 && !triggeredFinaleAt150) {
            triggeredFinaleAt150 = true;
            triggerFinaleDomain(world, dragonLoc);
            return;
        }

        // Finale phase rampage behaviors (after 150 HP trigger)
        if (triggeredFinaleAt150) {
            // Convert end stone on island to warden-style blocks (sculk/sculk shrieker) once
            if (!convertedIslandToWardenBlocks) {
                convertedIslandToWardenBlocks = true;
                convertIslandToWardenBlocks(world, dragonLoc);
            }

            // Rampage dragon fireball rain
            if (currentTick - lastFireRainTick >= 35) {
                lastFireRainTick = currentTick;
                rainDragonFireballs(world, dragonLoc);
            }

            // Almighty Push: launch every player & mob 20 blocks away into the air
            if (currentTick - lastAlmightyPushTick >= 240) {
                lastAlmightyPushTick = currentTick;
                castAlmightyPush(world, dragonLoc);
            }

            // Infinity: max 2 uses total, freezes all entities within 10 blocks for 10 seconds (200 ticks)
            if (infinityUsesRemaining > 0 && currentTick - lastInfinityTick >= 500) {
                if (hasEntityWithin(world, dragonLoc, INFINITY_RADIUS)) {
                    lastInfinityTick = currentTick;
                    infinityUsesRemaining--;
                    frozenTicksRemaining = 200;
                    world.playSound(dragonLoc, Sound.BLOCK_BEACON_ACTIVATE, 4.0f, 0.5f);
                    world.spawnParticle(Particle.REVERSE_PORTAL, dragonLoc, 180, 8, 5, 8, 0.05);
                }
            }

            // Below half health (1250 HP) in finale: pull scattered blocks inward toward the dragon
            if (hp <= MAX_HEALTH * 0.5 && currentTick - lastBlockPullTick >= 300) {
                lastBlockPullTick = currentTick;
                pullNearbyBlocksTowardDragon(world, dragonLoc);
            }

            // Hook for the final ability once ready
            triggerLastAbilityPlaceholder(world, dragonLoc, hp);
        }
    }

    private void castGravityManipulation(World world, Location dragonLoc) {
        world.playSound(dragonLoc, Sound.ENTITY_SHULKER_BULLET_HIT, 3.0f, 0.7f);
        world.playSound(dragonLoc, Sound.ENTITY_ENDER_DRAGON_FLAP, 3.0f, 0.8f);

        for (Player player : world.getPlayers()) {
            if (player.getLocation().distanceSquared(dragonLoc) > 160 * 160) continue;

            // Levitation for 15 seconds (300 ticks) + Feather Falling for 15 seconds
            player.addPotionEffect(new PotionEffect(PotionEffectType.LEVITATION, 300, 1, false, true, true));
            player.addPotionEffect(new PotionEffect(PotionEffectType.FEATHER_FALLING, 300, 2, false, true, true));

            // Wither for 30 seconds (600 ticks) + custom 0.5 HP/sec drain while levitating
            player.addPotionEffect(new PotionEffect(PotionEffectType.WITHER, 600, 0, false, true, true));
            startLevitatingWitherDrain(player);
        }
    }

    private void startLevitatingWitherDrain(Player player) {
        UUID uuid = player.getUniqueId();
        final int[] secondsLeft = {30};

        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            secondsLeft[0]--;
            Player online = Bukkit.getPlayer(uuid);
            if (online == null || !online.isOnline() || online.isDead() || secondsLeft[0] <= 0) {
                task.cancel();
                return;
            }
            if (online.hasPotionEffect(PotionEffectType.LEVITATION)) {
                double nextHealth = Math.max(0.0, online.getHealth() - 0.5);
                online.setHealth(nextHealth);
            }
        }, 20L, 20L);
    }

    private void rainDragonFireballs(World world, Location dragonLoc) {
        world.playSound(dragonLoc, Sound.ENTITY_BLAZE_SHOOT, 2.5f, 0.7f);
        world.playSound(dragonLoc, Sound.ENTITY_ENDER_DRAGON_SHOOT, 2.5f, 0.8f);

        List<Player> targets = new ArrayList<>();
        for (Player p : world.getPlayers()) {
            if (p.getLocation().distanceSquared(dragonLoc) <= 160 * 160) {
                targets.add(p);
            }
        }
        if (targets.isEmpty()) return;

        int count = Math.min(8, 3 + targets.size() / 3);
        for (int i = 0; i < count; i++) {
            Player target = targets.get(random.nextInt(targets.size()));
            Location spawnPos = target.getLocation().add(
                    random.nextInt(15) - 7,
                    22 + random.nextInt(8),
                    random.nextInt(15) - 7
            );

            DragonFireball fireball = world.spawn(spawnPos, DragonFireball.class, df -> {
                df.setShooter(boss);
                df.setDirection(new Vector(0, -1.15, 0));
            });
            spawnedMinions.add(fireball);
        }
    }

    private void spawnAggressiveEndermen(World world, Location center, int amount) {
        world.playSound(center, Sound.ENTITY_ENDERMAN_SCREAM, 4.0f, 0.6f);
        world.playSound(center, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 3.0f, 0.8f);

        for (int i = 0; i < amount; i++) {
            double angle = (2 * Math.PI * i) / amount;
            double radius = 6 + random.nextInt(24);
            Location spawnLoc = findSafeGround(world, center.getX() + Math.cos(angle) * radius, center.getZ() + Math.sin(angle) * radius, center.getBlockY());

            Enderman enderman = world.spawn(spawnLoc, Enderman.class, em -> {
                em.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, PotionEffect.INFINITE_DURATION, 2, false, false, false));
                em.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, PotionEffect.INFINITE_DURATION, 2, false, false, false));
                em.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, PotionEffect.INFINITE_DURATION, 1, false, false, false));
            });

            Player nearest = findNearestPlayer(world, spawnLoc);
            if (nearest != null) {
                enderman.setTarget(nearest);
            }
            spawnedMinions.add(enderman);
        }
    }

    private void triggerFinaleDomain(World world, Location center) {
        // Full heal back to 2500 HP
        AttributeInstance maxHp = boss.getAttribute(Attribute.MAX_HEALTH);
        if (maxHp != null) {
            maxHp.setBaseValue(MAX_HEALTH);
        }
        boss.setHealth(MAX_HEALTH);
        domainCenter = center.clone();

        // Purple sky / visual atmosphere + 5 seconds of roaring & screeching across mobs, animals, and Wardens
        world.setStorm(true);
        world.setThundering(true);
        world.spawnParticle(Particle.DRAGON_BREATH, center, 400, 35, 15, 35, 0.08);
        playFiveSecondScreechRoar(world, center);

        // Build 100-block radius black unbreakable domain sphere
        buildDomainSphere(world, domainCenter, DOMAIN_RADIUS);

        // Spawn 3 smaller weak Wardens (15% smaller scale, 50% damage) emerging from the ground
        spawnThreeWeakWardens(world, domainCenter);
    }

    private void playFiveSecondScreechRoar(World world, Location center) {
        for (int s = 0; s < 5; s++) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (boss == null || !boss.isValid()) return;
                Location loc = boss.getLocation();
                world.playSound(loc, Sound.ENTITY_ENDER_DRAGON_GROWL, 5.0f, 0.5f);
                world.playSound(loc, Sound.ENTITY_WARDEN_ROAR, 5.0f, 0.7f);
                world.playSound(loc, Sound.ENTITY_WARDEN_SONIC_BOOM, 4.0f, 0.8f);

                for (Entity entity : world.getNearbyEntities(loc, 120, 120, 120)) {
                    if (entity instanceof Mob mob) {
                        world.playSound(mob.getLocation(), Sound.ENTITY_RAVAGER_ROAR, 3.0f, 1.1f);
                        world.playSound(mob.getLocation(), Sound.ENTITY_ENDERMAN_SCREAM, 3.0f, 1.2f);
                    }
                }
            }, s * 20L);
        }
    }

    private void buildDomainSphere(World world, Location center, int radius) {
        domainSphereBlocks.clear();
        int cx = center.getBlockX();
        int cy = center.getBlockY();
        int cz = center.getBlockZ();

        // Shell thickness of 2 blocks so the black barrier is solid and unmistakable
        int outerSq = radius * radius;
        int innerSq = (radius - 2) * (radius - 2);

        for (int x = -radius; x <= radius; x += 2) {
            for (int y = -radius; y <= radius; y += 2) {
                for (int z = -radius; z <= radius; z += 2) {
                    int distSq = x * x + y * y + z * z;
                    if (distSq <= outerSq && distSq >= innerSq) {
                        Block b = world.getBlockAt(cx + x, cy + y, cz + z);
                        if (b.getType() != Material.BEDROCK) {
                            Location bLoc = b.getLocation();
                            originalArenaBlocks.putIfAbsent(bLoc, b.getType());
                            b.setType(Material.BLACK_CONCRETE, false);
                            domainSphereBlocks.add(bLoc);
                        }
                    }
                }
            }
        }
    }

    private void spawnThreeWeakWardens(World world, Location center) {
        double[][] offsets = {{12, 0}, {-10, 8}, {-8, -10}};
        for (double[] off : offsets) {
            Location emergeLoc = findSafeGround(world, center.getX() + off[0], center.getZ() + off[1], center.getBlockY())
                    .clone().add(0, -2.5, 0);

            Warden warden = world.spawn(emergeLoc, Warden.class, w -> {
                // 15% smaller than a normal Warden (0.85 scale)
                AttributeInstance scale = w.getAttribute(Attribute.SCALE);
                if (scale != null) {
                    scale.setBaseValue(0.85);
                }
                // Half normal Warden attack damage (50% damage)
                AttributeInstance atk = w.getAttribute(Attribute.ATTACK_DAMAGE);
                if (atk != null) {
                    atk.setBaseValue(atk.getBaseValue() * 0.5);
                }
                w.setAI(false);
            });
            spawnedMinions.add(warden);

            // Slowly emerge upward over ~3 seconds (60 ticks)
            for (int t = 1; t <= 30; t++) {
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (warden.isValid() && !warden.isDead()) {
                        warden.teleport(warden.getLocation().add(0, 0.083, 0));
                        warden.getWorld().playSound(warden.getLocation(), Sound.BLOCK_SCULK_SPREAD, 1.5f, 0.7f);
                    }
                }, t * 2L);
            }

            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (warden.isValid() && !warden.isDead()) {
                    warden.setAI(true);
                    Player nearest = findNearestPlayer(world, warden.getLocation());
                    if (nearest != null) {
                        warden.setTarget(nearest);
                    }
                }
            }, 62L);
        }
    }

    private void castAlmightyPush(World world, Location center) {
        world.playSound(center, Sound.ENTITY_WARDEN_SONIC_BOOM, 4.0f, 0.6f);
        world.playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 4.0f, 0.7f);
        world.spawnParticle(Particle.SONIC_BOOM, center, 25, 12, 6, 12, 0.1);

        for (Entity entity : world.getNearbyEntities(center, 65, 65, 65)) {
            if (entity.equals(boss)) continue;
            if (entity instanceof LivingEntity living) {
                Vector away = living.getLocation().toVector().subtract(center.toVector());
                if (away.lengthSquared() < 0.001) {
                    away = new Vector(1, 0.5, 0);
                }
                away.normalize().multiply(2.4);
                away.setY(1.35); // Launches upward into the air and ~20 blocks outward
                living.setVelocity(away);
                world.playSound(living.getLocation(), Sound.ENTITY_WIND_CHARGE_WIND_BURST, 2.0f, 0.8f);
            }
        }
    }

    private void applyInfinityFreeze(World world, Location center) {
        world.spawnParticle(Particle.SNOWFLAKE, center, 30, INFINITY_RADIUS, 4, INFINITY_RADIUS, 0.01);
        for (Entity entity : world.getNearbyEntities(center, INFINITY_RADIUS, INFINITY_RADIUS, INFINITY_RADIUS)) {
            if (entity.equals(boss)) continue;
            entity.setVelocity(new Vector(0, 0, 0));
            if (entity instanceof LivingEntity living) {
                living.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 10, 255, false, false, false));
                living.addPotionEffect(new PotionEffect(PotionEffectType.JUMP_BOOST, 10, 128, false, false, false));
                if (living instanceof Mob mob) {
                    mob.setAware(false);
                }
            }
        }
    }

    private void pullNearbyBlocksTowardDragon(World world, Location dragonLoc) {
        world.playSound(dragonLoc, Sound.ENTITY_ENDERMAN_TELEPORT, 3.0f, 0.5f);
        int bx = dragonLoc.getBlockX();
        int by = dragonLoc.getBlockY();
        int bz = dragonLoc.getBlockZ();

        int pulled = 0;
        for (int attempt = 0; attempt < 40 && pulled < 10; attempt++) {
            int ox = random.nextInt(37) - 18;
            int oy = random.nextInt(15) - 6;
            int oz = random.nextInt(37) - 18;
            Block b = world.getBlockAt(bx + ox, by + oy, bz + oz);

            if (b.getType() != Material.AIR
                    && b.getType() != Material.BEDROCK
                    && b.getType() != Material.BLACK_CONCRETE
                    && !wardenFloorBlocks.contains(b.getLocation())) {

                Material mat = b.getType();
                if (!mat.hasGravity()) {
                    b.setType(Material.AIR, false);
                    FallingBlock fb = world.spawnFallingBlock(b.getLocation().add(0.5, 0.5, 0.5), mat.createBlockData());
                    fb.setDropItem(false);
                    Vector pullVec = dragonLoc.toVector().subtract(fb.getLocation().toVector()).normalize().multiply(1.4);
                    pullVec.setY(Math.max(0.5, pullVec.getY()));
                    fb.setVelocity(pullVec);
                    spawnedMinions.add(fb);
                    pulled++;
                }
            }
        }
    }

    private void convertIslandToWardenBlocks(World world, Location center) {
        int cx = center.getBlockX();
        int cy = center.getBlockY();
        int cz = center.getBlockZ();
        int radius = 55;

        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                if (x * x + z * z > radius * radius) continue;
                for (int y = cy - 12; y <= cy + 6; y++) {
                    Block b = world.getBlockAt(cx + x, y, cz + z);
                    if (b.getType() == Material.END_STONE) {
                        Location loc = b.getLocation();
                        originalArenaBlocks.putIfAbsent(loc, Material.END_STONE);
                        Material replacement = (random.nextInt(7) == 0) ? Material.SCULK_SHRIEKER : Material.SCULK;
                        b.setType(replacement, false);
                        wardenFloorBlocks.add(loc);
                    }
                }
            }
        }
        world.playSound(center, Sound.BLOCK_SCULK_SHRIEKER_SHRIEK, 4.0f, 0.6f);
    }

    // Hook for the final ability once you finish designing it
    protected void triggerLastAbilityPlaceholder(World world, Location dragonLoc, double hp) {
        // Implement final ability logic here
    }

    @EventHandler
    public void onBlockBreak(BlockBreakEvent event) {
        Location loc = event.getBlock().getLocation();
        if (domainSphereBlocks.contains(loc)) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("§8This domain barrier cannot be broken until the Dragon dies.");
        }
    }

    @EventHandler
    public void onPlayerMove(PlayerMoveEvent event) {
        if (!triggeredFinaleAt150 || wardenFloorBlocks.isEmpty()) return;
        if (event.getFrom().getBlockX() == event.getTo().getBlockX()
                && event.getFrom().getBlockY() == event.getTo().getBlockY()
                && event.getFrom().getBlockZ() == event.getTo().getBlockZ()) {
            return;
        }

        Block standing = event.getTo().clone().add(0, -0.2, 0).getBlock();
        if (wardenFloorBlocks.contains(standing.getLocation())) {
            Player player = event.getPlayer();
            if (currentTick - lastWardenTouchDamageTick >= 20) {
                lastWardenTouchDamageTick = currentTick;
                // 1 second of withering + 0.5 heart (1.0 HP) of damage per second of contact
                player.addPotionEffect(new PotionEffect(PotionEffectType.WITHER, 20, 0, false, true, true));
                player.setHealth(Math.max(0.0, player.getHealth() - 1.0));
            }
        }
    }

    @EventHandler
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (boss != null && event.getDamager().equals(boss)) {
            event.setDamage(event.getDamage() * 1.35);
        }
    }

    @EventHandler
    public void onEntityDamage(EntityDamageEvent event) {
        if (boss != null && event.getEntity().equals(boss) && frozenTicksRemaining > 0) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onEntityDeath(EntityDeathEvent event) {
        if (boss != null && event.getEntity().equals(boss)) {
            cleanupAll(true);
        }
    }

    private void updateBossBar(World world, double hp) {
        if (bossBar == null) return;
        double clamped = Math.max(0.0, Math.min(MAX_HEALTH, hp));
        bossBar.setProgress(clamped / MAX_HEALTH);
        bossBar.setTitle("§5§lSOVEREIGN DRAGON §7(" + (int) Math.ceil(clamped) + "/" + (int) MAX_HEALTH + " HP)");

        for (Player p : world.getPlayers()) {
            if (!bossBar.getPlayers().contains(p)) {
                bossBar.addPlayer(p);
            }
        }
    }

    private boolean hasEntityWithin(World world, Location center, double radius) {
        for (Entity e : world.getNearbyEntities(center, radius, radius, radius)) {
            if (!e.equals(boss) && e instanceof LivingEntity) {
                return true;
            }
        }
        return false;
    }

    private Player findNearestPlayer(World world, Location loc) {
        Player best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Player p : world.getPlayers()) {
            double dSq = p.getLocation().distanceSquared(loc);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = p;
            }
        }
        return best;
    }

    private Location findSafeGround(World world, double x, double z, int startY) {
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        for (int y = startY + 8; y >= startY - 15; y--) {
            Block floor = world.getBlockAt(bx, y, bz);
            Block air1 = world.getBlockAt(bx, y + 1, bz);
            Block air2 = world.getBlockAt(bx, y + 2, bz);
            if (floor.getType().isSolid() && air1.isEmpty() && air2.isEmpty()) {
                return new Location(world, bx + 0.5, y + 1.0, bz + 0.5);
            }
        }
        return new Location(world, x, startY + 1.0, z);
    }

    public void cleanupAll(boolean restoreArenaBlocks) {
        frozenTicksRemaining = 0;

        if (bossBar != null) {
            bossBar.removeAll();
            bossBar = null;
        }

        for (Entity entity : spawnedMinions) {
            if (entity != null && entity.isValid()) {
                entity.remove();
            }
        }
        spawnedMinions.clear();

        if (restoreArenaBlocks && !originalArenaBlocks.isEmpty()) {
            for (Map.Entry<Location, Material> entry : originalArenaBlocks.entrySet()) {
                Block block = entry.getKey().getBlock();
                block.setType(entry.getValue(), false);
            }
        }
        originalArenaBlocks.clear();
        domainSphereBlocks.clear();
        wardenFloorBlocks.clear();

        if (boss != null && boss.isValid()) {
            boss.remove();
        }
        boss = null;
    }
}
