package com.akashic.futura.client;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.imageio.ImageIO;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.ResourceLocation;

import com.akashic.futura.Futura3D;
import com.akashic.futura.client.render.GeometryRenderer;
import com.akashic.futura.client.render.ModelTexture;
import com.akashic.futura.geo.FacePartition;
import com.akashic.futura.model.SkinImages;
import com.akashic.futura.net.SkinTextures;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.minecraft.MinecraftProfileTexture;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * The default look of a player who chose no model: his own Minecraft skin on the Steve or Alex model (the built-in
 * {@code misc/2_steve} and {@code misc/1_alex}, YSM skeletons whose UVs follow the 64x64 skin layout), Alex when the
 * skin is slim. The skin comes from the server when it sends one (protocol 5: what the proxy or a skin plugin gave it,
 * or the premium skin of the player's name), else from the player's profile ({@code textures} property, read without
 * the network like vanilla does); the image itself is downloaded here, because 1.7.10 crops what it downloads to the
 * old 64x32 layout, and normalized by {@link SkinImages}. Without a skin the player is drawn with Minecraft's Steve
 * skin on the Steve model, as vanilla draws him; a download that failed is tried again a few times.
 */
public final class PlayerSkins {

    public static final PlayerSkins INSTANCE = new PlayerSkins();

    /** The built-in models the skins are drawn on. */
    public static final String STEVE = ModelRegistry.BUILTIN + "misc/2_steve";
    public static final String ALEX = ModelRegistry.BUILTIN + "misc/1_alex";

    /** Entries of players not drawn for this long are freed. */
    private static final long FORGET_MS = 60_000;
    private static final int MAX_SKIN_BYTES = 1 << 20;
    /** Failed skins are tried again this often, at most {@link #MAX_ATTEMPTS} times in all. */
    private static final long RETRY_MS = 20_000;
    private static final int MAX_ATTEMPTS = 4;
    private static final ResourceLocation STEVE_SKIN = new ResourceLocation("textures/entity/steve.png");

    /** Minecraft's Steve skin, normalized (null until read, or if the resource packs lack it). */
    private static volatile BufferedImage steveSkin;
    private static volatile boolean steveRead;

    private final Map<UUID, Entry> entries = new HashMap<>();
    /** Skins the server sent (protocol 5), by player; {@link #NONE} when it has none for him. */
    private final Map<UUID, SkinTextures.Skin> serverSkins = new HashMap<>();
    private static final SkinTextures.Skin NONE = new SkinTextures.Skin("", false);
    private ExecutorService worker;
    /** Set by the harness for comparisons; null follows {@code own_skin_default} in the client options. */
    private Boolean override;
    private long ticks;

    private static final class Entry {

        final UUID player;
        final GameProfile profile;
        final boolean local;
        /** Set by the worker: whether the skin is slim, and its normalized 64x64 image (null: not read yet). */
        volatile boolean resolved;
        volatile boolean slim;
        volatile BufferedImage image;
        /** The URL the image came from (null: Steve, or none yet), and whether the last try failed. */
        volatile String source;
        volatile boolean failed;
        /** Render thread only: tries so far and when the next one may run. */
        int attempts;
        long retryAt;
        /** Render thread only: the uploaded skin and the renderer for the model it was baked against. */
        ModelTexture texture;
        BufferedImage textureOf;
        ClientModel bakedFor;
        BufferedImage bakedOf;
        GeometryRenderer renderer;
        long lastSeen;

        Entry(UUID player, GameProfile profile, boolean local) {
            this.player = player;
            this.profile = profile;
            this.local = local;
            // Steve until his own skin is read, so the model's own texture never shows meanwhile
            BufferedImage steve = steveSkin;
            this.image = steve;
            this.slim = steve == null && SkinImages.defaultSlim(player);
        }

        void release() {
            if (texture != null) {
                texture.release();
                texture = null;
            }
            textureOf = null;
            if (renderer != null) {
                renderer.delete();
                renderer = null;
            }
            bakedFor = null;
            bakedOf = null;
        }
    }

    private PlayerSkins() {}

    /** Off: players without a model get the YSM default model instead; null: the client option decides. */
    public void setEnabled(Boolean enabled) {
        this.override = enabled;
    }

    public boolean enabled() {
        return override != null ? override : ClientOptions.INSTANCE.ownSkinDefault();
    }

    /** The model a player without a chosen model is drawn with: Steve, or Alex for a slim skin. */
    public String modelKey(EntityPlayer player) {
        if (!enabled() || player == null) {
            return ModelRegistry.DEFAULT;
        }
        return entry(player).slim ? ALEX : STEVE;
    }

    /** Whether the player's own skin is ready to draw on {@code model}. */
    public boolean hasSkin(EntityPlayer player, ClientModel model) {
        return enabled() && player != null
            && model != null
            && (STEVE.equals(model.key) || ALEX.equals(model.key))
            && entry(player).image != null;
    }

    /** The player's skin texture (render thread: uploads it on first use), or null if he has none yet. */
    public ResourceLocation texture(EntityPlayer player) {
        Entry e = entry(player);
        BufferedImage image = e.image;
        if (image == null) {
            return null;
        }
        if (e.texture == null || e.textureOf != image) {
            if (e.texture != null) {
                e.texture.release();
            }
            e.texture = new ModelTexture(image);
            e.textureOf = image;
        }
        return e.texture.location();
    }

    /** The renderer of {@code model} with the face partitions of the player's skin (render thread). */
    public GeometryRenderer renderer(EntityPlayer player, ClientModel model) {
        Entry e = entry(player);
        BufferedImage image = e.image;
        if (image == null) {
            return null;
        }
        if (e.renderer == null || e.bakedFor != model || e.bakedOf != image) {
            if (e.renderer != null) {
                e.renderer.delete();
            }
            FacePartition.Baked baked = FacePartition
                .bake(model.loaded.main, FacePartition.Alpha.of(image), model.loaded.manifest.properties.forceCulling);
            e.renderer = new GeometryRenderer(model.loaded.main, baked);
            e.bakedFor = model;
            e.bakedOf = image;
        }
        return e.renderer;
    }

    private Entry entry(EntityPlayer player) {
        UUID id = player.getUniqueID();
        Entry e = entries.get(id);
        if (e == null) {
            steve(); // read once, here: a new entry shows Steve until his skin is read
            e = new Entry(id, player.getGameProfile(), player == Minecraft.getMinecraft().thePlayer);
            entries.put(id, e);
            resolve(e);
        }
        e.lastSeen = System.currentTimeMillis();
        return e;
    }

    /**
     * The skin the server knows for a player (protocol 5; {@code url} null: it has none). It wins over the profile's:
     * it is what the proxy or a skin plugin gave him, the one other players see. Render thread.
     */
    public void setServerSkin(UUID player, String url, boolean slim) {
        SkinTextures.Skin skin = url == null || !SkinTextures.trusted(url) ? NONE : new SkinTextures.Skin(url, slim);
        SkinTextures.Skin before = serverSkins.put(player, skin);
        Entry e = entries.get(player);
        if (e != null && !skin.equals(before) && (skin != NONE || e.failed)) {
            e.attempts = 0;
            resolve(e);
        }
    }

    /** Forgets what the server said (leaving it): the next server says again. */
    public void clearServerSkins() {
        serverSkins.clear();
    }

    private void resolve(Entry e) {
        if (worker == null) {
            worker = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "futura3d skins");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            });
        }
        e.attempts++;
        e.retryAt = System.currentTimeMillis() + RETRY_MS * e.attempts;
        SkinTextures.Skin fromServer = serverSkins.get(e.player);
        worker.execute(() -> {
            String url = null;
            boolean slim = false;
            try {
                if (fromServer != null && fromServer != NONE) {
                    url = fromServer.url;
                    slim = fromServer.slim;
                } else {
                    MinecraftProfileTexture skin = skinOf(e.profile, e.local);
                    if (skin != null && skin.getUrl() != null) {
                        url = skin.getUrl();
                        slim = SkinImages.slim(skin.getMetadata("model"));
                    }
                }
                if (url == null) {
                    // no skin anywhere: Minecraft's Steve, as vanilla draws him
                    BufferedImage steve = steve();
                    if (steve != null) {
                        e.slim = false;
                        e.image = steve;
                    }
                    e.source = null;
                    e.failed = false;
                    return;
                }
                if (url.equals(e.source) && e.image != null) {
                    e.failed = false;
                    return;
                }
                BufferedImage image = download(url, hash(url));
                e.slim = slim;
                e.image = image;
                e.source = url;
                e.failed = false;
            } catch (Exception ex) {
                e.failed = true;
                Futura3D.LOG.warn("Could not read the skin of {}: {}", e.profile.getName(), ex.toString());
            } finally {
                e.resolved = true;
            }
        });
    }

    /** The texture hash of a skin URL (its last part), for the cache file's name. */
    private static String hash(String url) {
        return url.substring(url.lastIndexOf('/') + 1);
    }

    /** Minecraft's own Steve skin from the resource packs, normalized (read once). */
    private static synchronized BufferedImage steve() {
        if (!steveRead) {
            steveRead = true;
            try (InputStream in = Minecraft.getMinecraft()
                .getResourceManager()
                .getResource(STEVE_SKIN)
                .getInputStream()) {
                BufferedImage image = ImageIO.read(in);
                steveSkin = image == null ? null : normalized(image);
            } catch (Exception ex) {
                Futura3D.LOG.warn("Could not read Minecraft's Steve skin: {}", ex.toString());
            }
        }
        return steveSkin;
    }

    private static MinecraftProfileTexture skinOf(GameProfile profile, boolean local) {
        com.mojang.authlib.minecraft.MinecraftSessionService sessions = Minecraft.getMinecraft()
            .func_152347_ac();
        Map<MinecraftProfileTexture.Type, MinecraftProfileTexture> textures;
        try {
            textures = sessions.getTextures(profile, false);
        } catch (RuntimeException e) {
            textures = new HashMap<>();
        }
        if (textures.isEmpty() && local) {
            // as vanilla's SkinManager: the local player's profile may lack its properties
            textures = sessions.getTextures(sessions.fillProfileProperties(profile, false), false);
        }
        return textures.get(MinecraftProfileTexture.Type.SKIN);
    }

    /** The skin image, from our cache ({@code futura3d/skins/<hash>.png}) or downloaded, normalized to 64x64. */
    private static BufferedImage download(String url, String hash) throws IOException {
        File dir = new File(Minecraft.getMinecraft().mcDataDir, "futura3d/skins");
        File cached = hash != null && hash.matches("[0-9a-fA-F]{8,128}") ? new File(dir, hash + ".png") : null;
        byte[] bytes = null;
        if (cached != null && cached.isFile()) {
            bytes = Files.readAllBytes(cached.toPath());
        }
        if (bytes == null) {
            HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection(
                Minecraft.getMinecraft()
                    .getProxy());
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(10_000);
            connection.setInstanceFollowRedirects(true);
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (out.size() + n > MAX_SKIN_BYTES) {
                        throw new IOException("skin over " + MAX_SKIN_BYTES + " bytes");
                    }
                    out.write(buf, 0, n);
                }
                bytes = out.toByteArray();
            } finally {
                connection.disconnect();
            }
            if (cached != null && (dir.isDirectory() || dir.mkdirs())) {
                File temp = new File(dir, hash + ".tmp");
                Files.write(temp.toPath(), bytes);
                Files.move(temp.toPath(), cached.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        BufferedImage image = ImageIO.read(new java.io.ByteArrayInputStream(bytes));
        if (image == null) {
            throw new IOException("not an image");
        }
        return normalized(image);
    }

    private static BufferedImage normalized(BufferedImage image) throws IOException {
        int w = image.getWidth();
        int h = image.getHeight();
        int[] pixels = SkinImages.normalize(image.getRGB(0, 0, w, h, null, 0, w), w, h);
        if (pixels == null) {
            throw new IOException("not a 64x64 or 64x32 skin: " + w + "x" + h);
        }
        BufferedImage out = new BufferedImage(SkinImages.SIZE, SkinImages.SIZE, BufferedImage.TYPE_INT_ARGB);
        out.setRGB(0, 0, SkinImages.SIZE, SkinImages.SIZE, pixels, 0, SkinImages.SIZE);
        return out;
    }

    /** Frees the skins of players not drawn for a minute (render thread). */
    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || ++ticks % 200 != 0) {
            return;
        }
        long now = System.currentTimeMillis();
        for (Iterator<Entry> it = entries.values()
            .iterator(); it.hasNext();) {
            Entry e = it.next();
            if (now - e.lastSeen > FORGET_MS) {
                e.release();
                it.remove();
            } else if (e.failed && e.attempts < MAX_ATTEMPTS && now >= e.retryAt) {
                e.failed = false;
                resolve(e); // the network or Mojang failed: try again
            }
        }
    }

    /**
     * Development (the render harness): gives a player a skin without his profile, or takes it away ({@code null}:
     * no skin, Minecraft's Steve skin). The image must be 64x64 or 64x32.
     */
    public void setTestSkin(EntityPlayer player, BufferedImage image, boolean slim) {
        Entry e = entry(player);
        e.release();
        e.slim = image == null ? false : slim;
        if (image == null) {
            e.image = steve();
            e.source = null;
            return;
        }
        int w = image.getWidth();
        int h = image.getHeight();
        int[] pixels = SkinImages.normalize(image.getRGB(0, 0, w, h, null, 0, w), w, h);
        BufferedImage out = new BufferedImage(SkinImages.SIZE, SkinImages.SIZE, BufferedImage.TYPE_INT_ARGB);
        out.setRGB(0, 0, SkinImages.SIZE, SkinImages.SIZE, pixels, 0, SkinImages.SIZE);
        e.image = out;
    }

    /** Frees every skin (models released, or leaving the world). */
    public void clear() {
        for (Entry e : entries.values()) {
            e.release();
        }
        entries.clear();
    }
}
