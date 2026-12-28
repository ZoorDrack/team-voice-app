package dev.teamvoice;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Looper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.function.BooleanSupplier;

import javax.crypto.AEADBadTagException;
import javax.crypto.KeyGenerator;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class StorageTest {
    @Test public void profileMigrationSelectionAndRemoval() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        var prefs = app.getSharedPreferences("voice", 0);
        prefs.edit().putString("address", "voice.example.org").putString("name", "Алиса").commit();
        ServerBook book = new ServerBook(prefs);
        ServerBook.Profile a = book.all().get(0);
        assertEquals("Алиса", a.nick);
        assertEquals("voice.example.org", a.address);
        var b = new ServerBook.Profile();
        b.address = "VOICE.example.org:9987";
        assertThrows(IllegalArgumentException.class, () -> book.save(null, b));
        b.address = "voice.example.org:9000";
        b.auto = true;
        book.save(null, b);
        a.auto = true;
        book.save(a, a);
        assertTrue(book.find(a.key()).auto);
        assertFalse(book.find(b.key()).auto);
        Rooms state = new Rooms(new org.json.JSONObject("""
            {"uid":"uid1","name":"Server","me":1,"room":2,"canTalk":false,"clients":[],
            "channels":[{"id":1,"parent":0,"order":0,"name":"A","locked":false,"codec":"OpusVoice"},
                        {"id":2,"parent":1,"order":0,"name":"B","locked":true,"codec":"OpusVoice"}]}
            """));
        book.remember(a, state);
        assertEquals("Server", book.find(a.key()).label());
        assertTrue(state.inChannel("A/B"));
        assertTrue(state.inChannel("/2"));
        assertFalse(state.inChannel("/1"));
        assertArrayEquals(new String[]{"A","A/B"}, book.paths(a.key()));
        book.save(a, null);
        book.save(b, null);
        assertTrue(new ServerBook(prefs).all().isEmpty());
        assertEquals(0, book.paths(a.key()).length);
    }

    @Test public void profilePasswordsSavedSeparatelyPinnedAndRemoved() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        var key = KeyGenerator.getInstance("AES").generateKey();
        var vault = new PasswordStore(app, () -> key);
        var p = new ServerBook.Profile();
        p.address = "chat.example.org";
        p.channel = "Клуб";
        Login login = new Login(p, new PasswordStore.Entry(p.key(), "first", "", true),
                new PasswordStore.Entry(p.roomKey(), "second", "", true));
        boolean[] saved = {false};
        vault.editProfile(null, login, () -> saved[0] = true, () -> fail("save"));
        await(() -> saved[0]);
        assertEquals("first", vault.read(p.key()).password);
        assertEquals("second", vault.read(p.roomKey()).password);
        vault.write(login.server, "uid");
        vault.write(login.channel, "uid");
        Login[] opened = {null};
        vault.open(p, result -> opened[0] = result, () -> fail("load"));
        await(() -> opened[0] != null);
        assertEquals("uid", opened[0].pin());
        assertTrue(opened[0].matches());
        Login conflict = new Login(p, opened[0].server, new PasswordStore.Entry(p.roomKey(), "second", "other", true));
        assertFalse(conflict.matches());
        saved[0] = false;
        vault.editProfile(p, null, () -> saved[0] = true, () -> fail("delete"));
        await(() -> saved[0]);
        assertNull(vault.read(p.key()));
        assertNull(vault.read(p.roomKey()));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void imagesSurviveReopeningAndObsoleteThemesAreIgnored() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        ImageCache disk = new ImageCache(context);
        String url = "https://example.org/photo.png";
        Bitmap bitmap = Bitmap.createBitmap(900, 200, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(0xff339966);
        disk.write(url, bitmap);
        assertTrue(disk.file(url).isFile());
        ImageCache reopened = new ImageCache(context);
        assertEquals(0xff339966, reopened.read(url, false).getPixel(5, 5));
        assertEquals(192, reopened.read(url, true).getWidth());
        assertNull(reopened.read("https://example.org/photo2.png", false));
        context.getSharedPreferences("artwork", 0).edit().putString("test","theme:3").commit();
        Artwork art = new Artwork(context);
        var target = art.forRoom("test", url, false, 10);
        target.setBounds(0, 0, 900, 200);
        Bitmap canvasImage = Bitmap.createBitmap(900,200, Bitmap.Config.ARGB_8888);
        var canvas = new android.graphics.Canvas(canvasImage);
        await(() -> {
            target.draw(canvas);
            return android.graphics.Color.green(canvasImage.getPixel(510,100)) > 110;
        });
        var next = art.forRoom("test",url,false,10);
        next.setBounds(0,0,900,200);
        next.draw(canvas);
        assertTrue(android.graphics.Color.green(canvasImage.getPixel(510,100)) > 110);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void bookmarkUsesCachedHeaderAndFollowsLocalOverrideAndServerReset() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        var prefs = app.getSharedPreferences("voice", 0);
        var book = new ServerBook(prefs);
        var p = new ServerBook.Profile();
        p.address = "team.example.org";
        book.save(null, p);
        String url = "https://example.org/cover.jpg?key=private";
        var data = new org.json.JSONObject("""
                {"uid":"test","name":"Server","me":1,"room":2,"canTalk":true,"clients":[],"channels":[]}
                """);
        book.remember(p, new Rooms(data.put("banner", url)));
        var saved = new ServerBook(prefs).find(p.key());
        assertEquals(ImageCache.id(url), saved.bannerId);
        assertFalse(prefs.getString("servers", "").contains("private"));
        Bitmap img = Bitmap.createBitmap(900, 200, Bitmap.Config.ARGB_8888);
        img.eraseColor(0xff339966);
        new ImageCache(app).write(url, img);
        var art = new Artwork(app);
        var offline = art.forBookmark(saved, 13);
        await(() -> android.graphics.Color.green(center(offline)) > 110);

        var input = new File(app.getCacheDir(), "override.png");
        img.eraseColor(0xffcc0055);
        try (var out = new FileOutputStream(input)) {
            assertTrue(img.compress(Bitmap.CompressFormat.PNG, 100, out));
        }
        String scope = Artwork.serverScope(saved.uid);
        art.importPhoto(scope, Uri.fromFile(input), ok -> assertTrue(ok));
        await(() -> app.getSharedPreferences("artwork", 0).contains(scope));
        assertTrue(android.graphics.Color.red(center(art.forBookmark(saved, 13))) > 150);
        art.reset(scope);
        var reverted = art.forBookmark(saved, 13);
        await(() -> android.graphics.Color.green(center(reverted)) > 110);
        book.remember(p, new Rooms(data.put("banner", "")));
        assertTrue(book.find(p.key()).bannerId.isEmpty());
        assertEquals(0xff1e283e, center(art.forBookmark(book.find(p.key()), 13)));
    }

    private int center(Artwork.Banner banner) {
        Bitmap result = Bitmap.createBitmap(100, 20, Bitmap.Config.ARGB_8888);
        banner.setBounds(0, 0, 100, 20);
        banner.draw(new android.graphics.Canvas(result));
        return result.getPixel(57, 10);
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + 5_000_000_000L;
        while (!condition.getAsBoolean() && System.nanoTime() < end) {
            Thread.sleep(10);
            shadowOf(Looper.getMainLooper()).idle();
        }
        assertTrue(condition.getAsBoolean());
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void switchingAddressesDoesNotLeakCredentialsAndUncheckingForgets() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Ui ui = new Ui(controller.get());
            var key = KeyGenerator.getInstance("AES").generateKey();
            var vault = new PasswordStore(controller.get(), () -> key);
            String host = Endpoint.parse("voice.example.org").scope();
            String other = Endpoint.parse("voice.example.org:9988").scope();
            vault.write(new PasswordStore.Entry(host, "test", "", true), "uid");
            var field = new PasswordField(ui, ui.line(true), "Пароль", vault);
            field.bind(host);
            field.bind(other);
            await(field::ready);
            assertEquals("", field.input.getText().toString());
            assertFalse(field.remember.isChecked());
            field.bind(host);
            await(field::ready);
            assertTrue(field.remember.isChecked());
            assertEquals("test", field.input.getText().toString());
            field.remember.performClick();
            assertEquals("", field.input.getText().toString());
            field.bind(other);
            field.bind(host);
            await(field::ready);
            assertFalse(field.remember.isChecked());
            assertNull(vault.read(host));
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void localPhotoIsCopiedAndRemovedOnReset() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        var artwork = new Artwork(context);
        var prefs = context.getSharedPreferences("artwork", 0);
        File input = new File(context.getCacheDir(), "example.png");
        try (var out = new FileOutputStream(input)) {
            var picture = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888);
            assertTrue(picture.compress(Bitmap.CompressFormat.PNG, 100, out));
        }
        String scope = "channel:test:id:8";
        artwork.importPhoto(scope, Uri.fromFile(input), ok -> assertTrue(ok));
        await(() -> prefs.contains(scope));
        String file = prefs.getString(scope, "");
        assertTrue(file.startsWith("photo-"));
        try (var stream = context.openFileInput(file)) {
            assertEquals(300, Artwork.decode(stream, 1024 * 1024).getHeight());
        }
        artwork.reset(scope);
        await(() -> !context.getFileStreamPath(file).exists());
        assertTrue(input.exists());
    }

    @Test public void passwordIsEncryptedAndBoundToEndpointAndServer() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        var prefs = context.getSharedPreferences("passwords", 0);
        var key = KeyGenerator.getInstance("AES").generateKey();
        PasswordStore vault = new PasswordStore(context, () -> key);
        String scope = Endpoint.parse("Voice.Example.org").scope();
        assertEquals(scope, Endpoint.parse("voice.example.org:9987").scope());
        String other = Endpoint.parse("voice.example.org:9988").scope();
        String password = "Личный пароль";
        vault.write(new PasswordStore.Entry(scope, password, "", false), "uid");
        assertNull(vault.read(scope));
        vault.write(new PasswordStore.Entry(scope, password, "", true), "uid");
        String ciphertext = prefs.getString(scope, "");
        assertFalse(ciphertext.isEmpty());
        assertFalse(ciphertext.contains(password));
        assertEquals(password, vault.read(scope).password);
        assertEquals("uid", vault.read(scope).pin);
        assertThrows(java.security.GeneralSecurityException.class, () -> vault.write(vault.read(scope), "changed"));
        vault.write(vault.read(scope), "uid");
        assertNotEquals(ciphertext, prefs.getString(scope, ""));
        assertNull(vault.read(other));
        prefs.edit().putString(other, ciphertext).commit();
        assertThrows(AEADBadTagException.class, () -> vault.read(other));
    }

    @Test public void channelCredentialsAreIsolatedByServerAndChannel() throws Exception {
        var c = new Rooms.Channel(42, 0, 0, "Общий", "OpusVoice", true);
        var d = new Rooms.Channel(11, 0, 0, "Общий", "OpusVoice", true);
        String json = """
                {"name":"Сервер","uid":"%s","me":1,"room":42,"canTalk":true,"channels":[],"clients":[]}
                """;
        Rooms first = new Rooms(new org.json.JSONObject(json.formatted("first")));
        Rooms second = new Rooms(new org.json.JSONObject(json.formatted("second")));
        assertNotEquals(first.scope(c), second.scope(c));
        assertNotEquals(first.scope(c), first.scope(d));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void bannerSizeAndProtocolLimits() throws Exception {
        assertTrue(Artwork.isHttps("https://example.org/test.webp"));
        for (String url : new String[]{"file:///data/data", "http://test", "https://x:y@example.org", "https://"}) {
            assertFalse(Artwork.isHttps(url));
        }
        byte[] junk = new byte[100];
        assertThrows(IOException.class, () -> Artwork.decode(new ByteArrayInputStream(junk), 64));
        assertThrows(IOException.class, () -> Artwork.decode(new ByteArrayInputStream(junk), 100));
        Bitmap wide = Bitmap.createBitmap(4096, 512, Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        wide.compress(Bitmap.CompressFormat.PNG, 100, out);
        Bitmap result = Artwork.decode(new ByteArrayInputStream(out.toByteArray()), 1024 * 1024);
        assertTrue(result.getWidth() <= 2048);
        assertEquals(8, result.getWidth() / result.getHeight());
    }
}
