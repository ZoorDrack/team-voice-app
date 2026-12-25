package dev.teamvoice;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;

import java.io.FileOutputStream;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "ru-rRU-w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ScreenTest {
    @Test public void loginAndSoundSettings() throws Exception {
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        VoiceService session = new VoiceService();
        org.robolectric.util.ReflectionHelpers.setField(session, "identity", new JSONObject());
        session.identityBusy = false;
        session.identityLabel = "Уровень 8  ·  O6AeRnv+G5pI9LmNrl2jU/i10Zo=";
        org.robolectric.Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
                new android.content.ComponentName(app, VoiceService.class), session.onBind(null));
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            View root = activity.findViewById(android.R.id.content);
            assertNotNull(find(root, "Мои серверы"));
            render(root, "empty");
            find(root, "Добавить сервер").performClick();
            assertTrue(find(root, "Сохранить и войти").isEnabled());
            assertFalse(((CheckBox) find(root, "Запомнить пароль")).isChecked());
            EditText password = (EditText) find(root, "Пароль сервера");
            assertNotNull(password.getTransformationMethod());
            find(root, "Показать пароль").performClick();
            assertNull(password.getTransformationMethod());
            find(root, "Скрыть пароль").performClick();
            ((EditText) find(root, "Как на сервере")).setText("Орбита");
            ((EditText) find(root, "Домен или IP:порт")).setText("voice.example.org:9987");
            ((EditText) find(root, "Ваше имя")).setText("Саша");
            ((EditText) find(root, "По умолчанию")).setText("Флудилка");
            find(root, "Выключать микрофон при входе").performClick();
            find(root, "Подключаться при запуске").performClick();
            await(() -> find(root, "Сохранить").isEnabled());
            render(root, "editor");
            find(root, "Сохранить").performClick();
            await(() -> find(root, "Мои серверы") != null);
            var book = new ServerBook(activity.getSharedPreferences("voice", 0));
            assertEquals(1, book.all().size());
            assertTrue(book.all().get(0).auto);
            for (String tag : new String[]{"Лобби", "Ночная смена"}) {
                var p = new ServerBook.Profile();
                p.title = tag;
                p.address = (tag.equals("Лобби") ? "play" : "night") + ".example.org";
                p.nick = "Саша";
                book.save(null, p);
            }
            activity.refresh();
            render(root, "servers");
            find(root, "Изменить Лобби").performClick();
            find(root, "Удалить сервер").performClick();
            ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            await(() -> book.all().size() == 2);
            assertNull(find(root, "Лобби"));
            find(root, "Настройки звука").performClick();
            assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing());
            ShadowAlertDialog.getLatestAlertDialog().dismiss();
        }
    }

    @Test public void roomTreeCollapsesAndWhisperIsExplicit() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = controller.get();
            VoiceService session = new VoiceService();
            session.sound = new SoundSettings(activity.getSharedPreferences("test", 0));
            session.rooms = new Rooms(new JSONObject("""
                {"type":"state","name":"Орбита","uid":"test","me":1,"room":1,"canTalk":true,
                "channels":[
                {"id":1,"parent":0,"order":0,"name":"Star Citizen","locked":false,"codec":"OpusVoice"},
                {"id":2,"parent":1,"order":0,"name":"Эскадрилья","locked":true,"codec":"OpusVoice"},
                {"id":3,"parent":0,"order":1,"name":"The Elder Scrolls Online","locked":false,"codec":"OpusVoice"},
                {"id":4,"parent":0,"order":3,"name":"Ночная смена","locked":false,"codec":"OpusVoice"},
                {"id":5,"parent":0,"order":4,"name":"Таверна","locked":false,"codec":"OpusVoice"},
                {"id":6,"parent":0,"order":5,"name":"Флудилка","locked":false,"codec":"OpusVoice"}],
                "clients":[
                {"id":1,"db":10,"channel":1,"name":"Саша","muted":false,"deaf":false,"away":false},
                {"id":3,"db":30,"channel":1,"name":"Феликс","avatar":"demo-avatar","muted":false,"deaf":false,"away":true,"awayText":"На обеде"},
                {"id":2,"db":20,"channel":1,"name":"Кирилл","muted":false,"deaf":false,"away":false}]}
                """));
            session.audio = new AudioEngine(activity, 0, message -> fail(message));
            session.audio.route = new AudioEngine.Route(0, 1, true, false, false);
            session.speakers.add(2);
            for (int i = 0; i < 36; i++) session.network.accept(new JSONObject()
                    .put("incoming", i == 17 ? 1.4 : 0).put("outgoing", 0)
                    .put("ping", 32 + i % 7).put("deviation", 1.3).put("idle", 148));
            Bitmap portrait = Bitmap.createBitmap(96,96,Bitmap.Config.ARGB_8888);
            portrait.eraseColor(Ui.ACTIVE);
            new Ui(activity).icon(R.drawable.layers, Ui.ACCENT, 48).draw(new Canvas(portrait));
            new ImageCache(activity).write("avatar:test:demo-avatar", portrait);
            ChannelPanel panel = new ChannelPanel(new Ui(activity), session, () -> {}, scope -> {});
            activity.setContentView(panel.body);
            panel.refresh();
            render(panel.body, "ready");
            AvatarView away = (AvatarView)find(panel.body, "Отошёл · На обеде");
            await(away::hasImage);
            Bitmap icon = Bitmap.createBitmap(80, 72, Bitmap.Config.ARGB_8888);
            away.draw(new Canvas(icon));
            boolean whiteLetter = false;
            for (int x = 40; x < 72; x++) for (int y = 41; y < 57; y++) {
                if (android.graphics.Color.red(icon.getPixel(x,y)) > 200) whiteLetter = true;
            }
            assertTrue("AFK badge must contain readable text", whiteLetter);
            render(panel.body, "channels");
            ListView tree = (ListView) panel.body.getChildAt(2);
            assertEquals(9, tree.getCount());
            assertNotNull(find(tree, "Отошёл · На обеде"));
            find(panel.body, "Статус подключения").performClick();
            var dialogStats = ShadowAlertDialog.getLatestAlertDialog();
            View status = dialogStats.getWindow().getDecorView();
            assertNotNull(find(status, "00:02:28"));
            render((View) find(status, "Статус подключения").getParent(), "status", 690, 700);
            dialogStats.dismiss();
            session.speakers.clear();
            session.speakers.add(-2);
            panel.meter();
            assertNotNull(find(tree, "Шёпот"));
            session.speakers.clear();
            panel.meter();
            assertNull(find(tree, "Шёпот"));
            ((View) find(tree, "Эскадрилья").getParent()).performClick();
            var prompt = ShadowAlertDialog.getLatestAlertDialog();
            assertFalse(((CheckBox) find(prompt.getWindow().getDecorView(), "Запомнить пароль")).isChecked());
            prompt.dismiss();
            View room = (View) find(tree, "Star Citizen").getParent();
            assertTrue(room.performLongClick());
            var dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNull(find(dialog.getWindow().getDecorView(), "Гавань"));
            assertNotNull(find(dialog.getWindow().getDecorView(), "Выбрать изображение"));
            String scope = session.rooms.scope(session.rooms.channels.get(1L));
            var saved = activity.getSharedPreferences("artwork", 0);
            saved.edit().putString(scope, "theme:5").commit();
            ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals("", saved.getString(scope, ""));
            find(tree, "Развернуть", "Свернуть").performClick();
            assertEquals(5, tree.getCount());
            session.whisperTo(session.rooms.peers.get(2));
            panel.refresh();
            assertNotNull(find(panel.body, "Шёпот  ·  Кирилл"));
        }
    }

    private static View find(View root, String... labels) {
        for (String label : labels) {
            if (label.equals(root.getContentDescription()) ||
                (root instanceof TextView t && label.equals(t.getText().toString()))) return root;
        }
        if (root instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i), labels);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void render(View view, String name) throws Exception {
        render(view,name,780,1580);
    }

    private static void await(java.util.function.BooleanSupplier check) throws Exception {
        for (int i=0; i<250 && !check.getAsBoolean(); i++) {
            Thread.sleep(10);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }
        assertTrue(check.getAsBoolean());
    }

    private static void render(View view, String name, int w, int h) throws Exception {
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, w, h);
        Bitmap image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        image.eraseColor(Ui.BG);
        view.draw(new Canvas(image));
        String folder = System.getProperty("testScreens");
        if (folder != null) try (var stream = new FileOutputStream(folder + name + ".png")) {
            image.compress(Bitmap.CompressFormat.PNG, 100, stream);
        }
    }
}
