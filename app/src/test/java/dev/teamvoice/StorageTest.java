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
        artwork.choose(scope, -1);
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
