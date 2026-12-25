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
            assertTrue(find(root, "Подключиться").isEnabled());
            assertFalse(((CheckBox) find(root, "Запомнить пароль")).isChecked());
            EditText password = (EditText) find(root, "Если требуется");
            assertNotNull(password.getTransformationMethod());
            render(root, "login");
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
                {"id":2,"db":20,"channel":1,"name":"Кирилл","muted":false,"deaf":false,"away":false}]}
                """));
            session.audio = new AudioEngine(activity, 0, message -> fail(message));
            session.audio.route = new AudioEngine.Route(0, 1, true, false, false);
            session.speakers.add(2);
            ChannelPanel panel = new ChannelPanel(new Ui(activity), session, () -> {}, scope -> {});
            activity.setContentView(panel.body);
            panel.refresh();
            render(panel.body, "channels");
            ListView tree = (ListView) panel.body.getChildAt(2);
            assertEquals(8, tree.getCount());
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
            find(dialog.getWindow().getDecorView(), "Гавань").performClick();
            String scope = session.rooms.scope(session.rooms.channels.get(1L));
            var saved = activity.getSharedPreferences("artwork", 0);
            assertEquals("theme:5", saved.getString(scope, ""));
            assertTrue(room.performLongClick());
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
        int w = 780, h = 1580;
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
