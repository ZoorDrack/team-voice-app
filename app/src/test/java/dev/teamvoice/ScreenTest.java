package dev.teamvoice;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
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
        org.robolectric.Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
                new android.content.ComponentName(app, VoiceService.class), session.onBind(null));
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            View root = activity.findViewById(android.R.id.content);
            assertNotNull(find(root, "Подключиться"));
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
                {"type":"state","name":"Команда","me":1,"room":2,"canTalk":true,
                "channels":[
                {"id":2,"parent":0,"order":0,"name":"Общий","locked":false,"codec":"OpusVoice"},
                {"id":5,"parent":2,"order":0,"name":"Переговорная","locked":true,"codec":"OpusVoice"},
                {"id":6,"parent":0,"order":2,"name":"Лобби","locked":false,"codec":"OpusVoice"}],
                "clients":[
                {"id":1,"db":10,"channel":2,"name":"Саша","muted":false,"deaf":false,"away":false},
                {"id":2,"db":20,"channel":2,"name":"Кирилл","muted":false,"deaf":false,"away":false}]}
                """));
            session.audio = new AudioEngine(activity, 0, message -> fail(message));
            session.audio.route = new AudioEngine.Route(0, 2, true, false, false);
            session.speakers.add(2);
            ChannelPanel panel = new ChannelPanel(new Ui(activity), session, () -> {});
            activity.setContentView(panel.body);
            panel.refresh();
            render(panel.body, "channels");
            ListView tree = (ListView) panel.body.getChildAt(2);
            assertEquals(5, tree.getCount());
            find(tree, "Развернуть", "Свернуть").performClick();
            assertEquals(2, tree.getCount());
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
