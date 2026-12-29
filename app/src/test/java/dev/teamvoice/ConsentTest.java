package dev.teamvoice;

import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.TextView;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;

import static dev.teamvoice.ScreenTest.find;
import static dev.teamvoice.ScreenTest.render;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "ru-rRU-w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ConsentTest {
    private static View content(MainActivity activity) {
        return activity.findViewById(android.R.id.content);
    }

    private static boolean contains(View view, String text) {
        if (view instanceof TextView t && t.getText().toString().contains(text)) return true;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++)
                if (contains(group.getChildAt(i), text)) return true;
        }
        return false;
    }

    private static void service() {
        var app = RuntimeEnvironment.getApplication();
        var session = new VoiceService();
        ReflectionHelpers.setField(session, "identity", new JSONObject());
        session.identityBusy = false;
        shadowOf(app).setComponentNameAndServiceForBindService(
                new ComponentName(app, VoiceService.class), session.onBind(null));
    }

    private static AlertDialog latest() {
        return ShadowAlertDialog.getLatestAlertDialog();
    }

    @Test public void firstRunNeedsBothChoicesAndDocumentsAreReadableOffline() throws Exception {
        service();
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            var activity = controller.get();
            var root = content(activity);
            render(root, "welcome92", 1080, 1920);
            assertNull(ReflectionHelpers.getField(activity, "book"));
            assertFalse((boolean) ReflectionHelpers.getField(activity, "bound"));
            for (var doc : Legal.Document.values()) {
                find(root, doc.title).performClick();
                var dialog = latest();
                var page = dialog.getWindow().getDecorView();
                assertTrue(contains(page, "Редакция от"));
                assertTrue(contains(page, Legal.EMAIL));
                assertFalse(contains(page, "<p>"));
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
                shadowOf(Looper.getMainLooper()).idle();
                Intent intent = shadowOf(activity).getNextStartedActivity();
                assertEquals(Intent.ACTION_VIEW, intent.getAction());
                assertEquals(Legal.SITE + doc.file, intent.getDataString());
            }
            var terms = (CheckBox) find(root, "Принимаю пользовательское соглашение");
            var data = (CheckBox) find(root, "Даю согласие на обработку персональных данных");
            var next = find(root, "Продолжить");
            assertFalse(terms.isChecked());
            assertFalse(data.isChecked());
            assertFalse(next.isEnabled());
            terms.performClick();
            assertFalse(next.isEnabled());
            terms.performClick();
            data.performClick();
            assertFalse(next.isEnabled());
            assertFalse(Legal.accepted(activity));
            terms.performClick();
            assertTrue(next.isEnabled());
            next.performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(Legal.accepted(activity));
            assertNotNull(find(root, "Настройки"));
            assertTrue((boolean) ReflectionHelpers.getField(activity, "bound"));
        }
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            var root = content(controller.get());
            assertNull(find(root, "Продолжить"));
            find(root, "Настройки").performClick();
            var settings = latest();
            find(settings.getWindow().getDecorView(), "О приложении").performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertNotNull(find(latest().getWindow().getDecorView(), BuildConfig.VERSION_NAME));
            StoreMediaTest.modal(root, latest(), "about92");
            settings.dismiss();
        }
    }

    @Test public void newRevisionBlocksSavedAutoconnectAndDeclineDoesNotPersist() {
        var app = RuntimeEnvironment.getApplication();
        var book = new ServerBook(app.getSharedPreferences("voice", 0));
        var profile = new ServerBook.Profile();
        profile.address = "test.example.org";
        profile.nick = "Тест";
        profile.auto = true;
        book.save(null, profile);
        Legal.accept(app);
        app.getSharedPreferences("legal", 0).edit().putString("revision", "old").apply();
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            var activity = controller.get();
            activity.refresh();
            assertNull(ReflectionHelpers.getField(activity, "book"));
            assertFalse((boolean) ReflectionHelpers.getField(activity, "bound"));
            find(content(activity), "Выйти").performClick();
            assertTrue(activity.isFinishing());
        }
        assertFalse(Legal.accepted(app));
        assertTrue(book.all().get(0).auto);
    }

    @Test public void aboutContactLicensesAndConfirmedWithdrawal() {
        var app = RuntimeEnvironment.getApplication();
        service();
        Legal.accept(app);
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            var activity = controller.get();
            find(content(activity), "Настройки").performClick();
            find(latest().getWindow().getDecorView(), "О приложении").performClick();
            var about = latest().getWindow().getDecorView();
            find(about, Legal.EMAIL).performClick();
            var email = shadowOf(activity).getNextStartedActivity();
            assertEquals(Intent.ACTION_SENDTO, email.getAction());
            assertEquals("mailto:" + Legal.EMAIL, email.getDataString());
            find(about, "Лицензии компонентов").performClick();
            assertTrue(contains(latest().getWindow().getDecorView(), "AndroidSVG"));
            latest().dismiss();
            var revoke = find(about, "Отозвать согласие");
            revoke.performClick();
            latest().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(Legal.accepted(activity));
            revoke.performClick();
            latest().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(Legal.accepted(app));
            assertNotNull(find(content(controller.get()), "Продолжить"));
        }
    }
}
