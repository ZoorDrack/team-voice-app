package dev.teamvoice;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.*;
import android.util.LruCache;
import android.view.View;
import android.widget.SeekBar;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;

import java.io.FileOutputStream;
import java.util.List;

import static dev.teamvoice.ScreenTest.*;
import static org.junit.Assert.*;

/** Render real Android views with offline fixtures only. No account, server or device data. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "ru-rRU-w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class StoreMediaTest {
    private static final int WIDTH = 1080, HEIGHT = 1920;
    private static final String[] SERVERS = {"Орбита", "Северное сияние", "Вечерний клуб", "За горизонтом"};
    private static final String[] HOSTS = {"orbit", "north", "club", "sunset"};
    private static final int[][] SKIES = {
            {0xff40649c, 0xffffb792}, {0xff05517d, 0xff64f4d0},
            {0xff54218a, 0xffff8cbe}, {0xff762651, 0xffffb954},
            {0xff201a75, 0xff91bdff}
    };

    private static void save(Bitmap image, String file) throws Exception {
        String dir = System.getProperty("testScreens");
        if (dir == null) return;
        try (var stream = new FileOutputStream(dir + "store-" + file + ".png")) {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, stream));
        }
    }

    private static void cache(String key, Bitmap image) {
        LruCache<String, Bitmap> images = ReflectionHelpers.getStaticField(Artwork.class, "CACHE");
        images.put(key, image);
    }

    private static String avatar(int id) {
        var image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
        var canvas = new Canvas(image);
        var paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        int[] sky = SKIES[id % SKIES.length];
        paint.setShader(new LinearGradient(0, 0, 0, 96, sky[0], sky[1], Shader.TileMode.CLAMP));
        canvas.drawPaint(paint);
        paint.setShader(null);
        paint.setColor(0xfffff8da);
        canvas.drawCircle(30 + id * 12, 45, 22, paint);
        var ridge = new Path();
        ridge.moveTo(0, 98);
        ridge.lineTo(35, 40 + id * 6);
        ridge.lineTo(65, 87);
        ridge.lineTo(107, 60);
        ridge.lineTo(128, 84);
        ridge.lineTo(128, 128);
        ridge.lineTo(0, 128);
        ridge.close();
        paint.setColor(0xff172441);
        canvas.drawPath(ridge, paint);
        String key = "portrait" + id;
        cache("avatar:demo:" + key, image);
        return key;
    }

    // Test-only artwork for the fictitious servers and channels.
    private static String scene(int index) {
        String url = "https://example.org/art/" + index;
        if (index == 0) {
            cache(ImageCache.id(url), sampleBanner());
            return url;
        }
        Bitmap b = Bitmap.createBitmap(1000, 240, Bitmap.Config.ARGB_8888);
        var canvas = new Canvas(b);
        var paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        int[] colors = SKIES[index % SKIES.length];
        paint.setShader(new LinearGradient(0, 0, 0, 160, colors[0], colors[1], Shader.TileMode.CLAMP));
        canvas.drawPaint(paint);
        paint.setShader(null);
        var random = new java.util.Random(index * 17L);
        paint.setColor(0xaaffffff);
        for (int i = 0; i < 130; ++i)
            canvas.drawCircle(random.nextInt(1000), random.nextInt(120), random.nextFloat() * 1.7f, paint);
        paint.setColor(0xfffff7dd);
        canvas.drawCircle(625 + index * 29 % 150, 88, index % 2 == 0 ? 48 : 34, paint);
        for (int i = 0; i < 3; i++) {
            Path ridge = new Path();
            ridge.moveTo(0, 240);
            for (int x = 0; x <= 1050; x += 50)
                ridge.lineTo(x, 118 + i * 39 + random.nextInt(56) - 42);
            ridge.lineTo(1050, 240);
            ridge.close();
            paint.setColor(new int[]{0x7d171a49, 0xab131938, 0xff151b30}[i]);
            canvas.drawPath(ridge, paint);
        }
        cache(ImageCache.id(url), b);
        return url;
    }

    static void modal(View root, AlertDialog dialog, String file) throws Exception {
        var image = render(root, null, WIDTH, HEIGHT);
        var canvas = new Canvas(image);
        canvas.drawColor(0x88000000);
        var window = dialog.getWindow().getDecorView();
        window.measure(View.MeasureSpec.makeMeasureSpec(WIDTH - 72, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(HEIGHT - 150, View.MeasureSpec.AT_MOST));
        int w = window.getMeasuredWidth(), h = window.getMeasuredHeight();
        window.layout(0, 0, w, h);
        canvas.translate((WIDTH - w) / 2f, (HEIGHT - h) / 2f);
        window.draw(canvas);
        save(image, file);
        dialog.dismiss();
    }

    @Test public void roomsChatAndControls() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = controller.get();
            var ui = new Ui(activity);
            var service = new VoiceService();
            var prefs = activity.getSharedPreferences("voice", 0);
            service.sound = new SoundSettings(prefs);
            service.audio = new AudioEngine(activity, 0, message -> fail(message));
            service.audio.route = new AudioEngine.Route(0, 1, true, false, false);
            var state = new JSONObject().put("name", SERVERS[0]).put("uid", "demo").put("me", 1)
                    .put("room", 1).put("canTalk", true).put("banner", scene(0));
            var rooms = new JSONArray();
            for (String name : List.of("Общий сбор", "Команда Альфа", "Команда Бета", "Кинозал", "Перерыв")) {
                int n = rooms.length();
                rooms.put(new JSONObject().put("id", n + 1).put("name", name).put("order", n)
                        .put("locked", n == 2).put("parent", 0).put("codec", "OpusVoice")
                        .put("banner", scene(n + 1)));
            }
            var peers = new JSONArray();
            for (String name : List.of("Луч", "Лиса", "Сова", "Кит", "Рысь", "Искра")) {
                int id = peers.length() + 1;
                peers.put(new JSONObject().put("id", id).put("db", id).put("name", name)
                        .put("channel", id <= 4 ? 1 : 2).put("muted", id == 4).put("avatar", avatar(id))
                        .put("deaf", false).put("away", id == 3));
            }
            service.rooms = new Rooms(state.put("channels", rooms).put("clients", peers));
            service.speakers.add(2);
            for (int i = 0; i < 36; i++) service.network.accept(new JSONObject()
                    .put("incoming", 0).put("outgoing", 0).put("ping", 26 + (i * 3) % 8)
                    .put("deviation", 1.3).put("idle", 148));
            var panel = new ChannelPanel(ui, service, () -> {}, scope -> {});
            View root = panel.body;
            activity.setContentView(root);
            panel.refresh();
            render(root, "store-01-rooms", WIDTH, HEIGHT);
            assertNotNull(find(root, "Общий сбор"));
            ((View) find(root, "Лиса").getParent()).performClick();
            var controls = ShadowAlertDialog.getLatestAlertDialog();
            ((SeekBar) find(controls.getWindow().getDecorView(), "Громкость участника")).setProgress(75);
            modal(root, controls, "03-voice");
            BlockDialog.edit(ui, service, BlockList.Entry.from(service.rooms, service.rooms.peers.get(2)), () -> {});
            var privacy = ShadowAlertDialog.getLatestAlertDialog();
            var loop = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper());
            loop.idle();
            var voice = (android.widget.Switch) find(privacy.getWindow().getDecorView(), "Голос в комнате");
            voice.performClick();
            loop.idleFor(java.time.Duration.ofMillis(350));
            voice.jumpDrawablesToCurrentState();
            assertFalse(voice.isChecked());
            modal(root, privacy, "07-block");
            find(root, "Статус подключения").performClick();
            modal(root, ShadowAlertDialog.getLatestAlertDialog(), "04-connection");
            var sound = new SoundDialog(ui, prefs, service.audio, () -> {}, () -> {}, null,
                    () -> BlockDialog.show(ui, service), () -> {});
            modal(root, sound.dialog, "05-audio");
            long t = 1717261200000L;
            var log = service.chats;
            log.restore(log.conversation(1), List.of(
                    ChatLog.Message.saved(false, "Лиса", "Встречаемся в семь у моста. Кто возьмёт термос?", t),
                    ChatLog.Message.saved(false, "Кит", "Я возьму. И пару кружек.", t + 60000),
                    ChatLog.Message.saved(true, "", "Тогда с меня печенье!", t + 180000)));
            find(root, "Комната").performClick();
            render(root, null, WIDTH, HEIGHT);
            render(root, "store-02-chat", WIDTH, HEIGHT);
            assertNotNull(find(root, "Тогда с меня печенье!"));
        }
    }

    @Test public void bookmarksAndIcon() throws Exception {
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        Legal.accept(app);
        var session = new VoiceService();
        ReflectionHelpers.setField(session, "identity", new JSONObject());
        session.identityBusy = false;
        org.robolectric.Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
                new android.content.ComponentName(app, VoiceService.class), session.onBind(null));
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            var activity = controller.get();
            var book = new ServerBook(activity.getSharedPreferences("voice", 0));
            for (int i = 0; i < HOSTS.length; i++) {
                var p = new ServerBook.Profile();
                p.title = SERVERS[i];
                p.nick = "Луч";
                p.address = HOSTS[i] + ".example.org";
                p.uid = HOSTS[i];
                p.bannerId = ImageCache.id(scene(i));
                p.auto = i == 0;
                book.save(null, p);
            }
            activity.refresh();
            View root = activity.findViewById(android.R.id.content);
            render(root, "store-06-servers", WIDTH, HEIGHT);
            assertNotNull(find(root, SERVERS[0]));
            Bitmap icon = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888);
            icon.setHasAlpha(false);
            icon.eraseColor(activity.getColor(R.color.background));
            var mark = activity.getDrawable(R.drawable.brand);
            mark.setBounds(-128, -128, 640, 640);
            mark.draw(new Canvas(icon));
            save(icon, "icon");
        }
    }
}
