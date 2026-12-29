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
    @Test public void chooseCommunicationDevice() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            var activity = controller.get();
            var manager = activity.getSystemService(android.media.AudioManager.class);
            var speaker = org.robolectric.shadows.AudioDeviceInfoBuilder.newBuilder()
                    .setType(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER).build();
            var phone = org.robolectric.shadows.AudioDeviceInfoBuilder.newBuilder()
                    .setType(android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE).build();
            org.robolectric.Shadows.shadowOf(manager).setAvailableCommunicationDevices(java.util.List.of(speaker, phone));
            var prefs = activity.getSharedPreferences("voice", 0);
            prefs.edit().putBoolean("speaker", true).apply();
            var mic = org.robolectric.shadows.AudioDeviceInfoBuilder.newBuilder()
                    .setType(android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC).build();
            // Robolectric's builder only translates output types. Set the Android input port explicitly.
            Object port = org.robolectric.util.ReflectionHelpers.getField(mic, "mPort");
            org.robolectric.util.ReflectionHelpers.setField(port, "mType", 0x80000004);
            assertEquals(android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC, mic.getType());
            var headset = org.robolectric.shadows.AudioDeviceInfoBuilder.newBuilder()
                    .setType(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO).build();
            Object bt = org.robolectric.util.ReflectionHelpers.getField(headset, "mPort");
            org.robolectric.util.ReflectionHelpers.setField(bt, "mName", "BT Headset");
            org.robolectric.Shadows.shadowOf(manager).setInputDevices(java.util.List.of(mic, headset));
            org.robolectric.Shadows.shadowOf(manager).setAvailableCommunicationDevices(java.util.List.of(speaker, phone, headset));
            var routes = new AudioDevices(activity);
            Runnable apply = () -> routes.select(new SoundSettings(prefs));
            apply.run();
            assertEquals(speaker, manager.getCommunicationDevice());
            DeviceSheet.show(new Ui(activity), null, apply);
            View root = org.robolectric.shadows.ShadowDialog.getLatestDialog().getWindow().getDecorView();
            View sheet = find(root, "Смахните вниз, чтобы закрыть");
            assertNull(find(root, "Закрыть"));
            assertNotNull(find(root, "Микрофон телефона"));
            render(sheet, "routes", 780, 1250);
            ((View) find(root, "Микрофон телефона").getParent()).performClick();
            assertEquals("mic", new SoundSettings(prefs).input);
            AudioDevices.choose(prefs, manager, false, headset);
            apply.run();
            assertEquals("", new SoundSettings(prefs).input);
            assertEquals(headset, manager.getCommunicationDevice());
            ((View) find(root, "Телефон").getParent()).performClick();
            assertEquals(phone, manager.getCommunicationDevice());
            routes.onAudioDevicesRemoved(new android.media.AudioDeviceInfo[]{phone});
            assertNull(manager.getCommunicationDevice());
            assertEquals("", new SoundSettings(prefs).output);
            var dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog();
            for (int action : new int[]{0, 2, 1}) {
                var event = android.view.MotionEvent.obtain(100, 100 + action * 50,
                        action, 220f, action == 0 ? 20f : 400f, 0);
                sheet.dispatchTouchEvent(event);
                event.recycle();
            }
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                    .idleFor(java.time.Duration.ofMillis(500));
            assertFalse(dialog.isShowing());
            routes.close();
        }
    }

    @Test public void eventSoundSettingsAreIndependentAndPersist() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            var activity = controller.get();
            var pack = new SoundPack(activity);
            activity.getSystemService(android.media.AudioManager.class)
                    .setRingerMode(android.media.AudioManager.RINGER_MODE_VIBRATE);
            var pick = new java.util.concurrent.atomic.AtomicReference<SoundEvent>();
            new EventDialog(new Ui(activity), pick::set, () -> {});
            var dialog = ShadowAlertDialog.getLatestAlertDialog();
            renderDialog(dialog, "soundCues");
            View page = dialog.getWindow().getDecorView();
            var silent = (android.widget.Switch) find(page, "Звуки в беззвучном режиме и при вибрации");
            assertTrue(silent.isChecked());
            assertNull(pack.muteReason());
            silent.performClick();
            assertFalse(new SoundPack(activity).inSilentMode());
            assertNotNull(pack.muteReason());
            var warning = find(page, pack.muteReason());
            assertEquals(View.VISIBLE, warning.getVisibility());
            renderDialog(dialog, "soundSilent");
            silent.performClick();
            assertEquals(View.GONE, warning.getVisibility());
            var event = SoundEvent.MOVED_IN;
            var toggle = (android.widget.Switch) find(page, event.label);
            assertTrue(toggle.isChecked());
            for (var cue : SoundEvent.values()) {
                assertNotNull(find(page, "Слушать · " + cue.label));
                assertNotNull(find(page, "Заменить · " + cue.label));
            }
            toggle.performClick();
            assertFalse(pack.enabled(event));
            assertTrue(pack.enabled(SoundEvent.MOVED_OUT));
            ((android.widget.SeekBar) find(page, "Громкость уведомлений")).setProgress(37);
            assertEquals(37, pack.volume());
            if (pack.hasVoices()) {
                find(page, "Мужской").performClick();
                assertEquals("notifications/default_male/connected.wav", pack.asset(SoundEvent.CONNECTED));
                assertEquals("notifications/default/chat_message_inbound.wav", pack.asset(SoundEvent.ROOM_MESSAGE));
                find(page, "Женский").performClick();
                for (var cue : SoundEvent.values()) assertNotNull(pack.asset(cue));
            }
            var scroll = (android.widget.ScrollView) toggle.getParent().getParent().getParent();
            scroll.scrollTo(0, ((View) toggle.getParent()).getTop() - 70);
            renderDialog(dialog, "soundRooms");
            find(page, "Заменить · " + event.label).performClick();
            var choice = ShadowAlertDialog.getLatestAlertDialog();
            renderDialog(choice, "soundChoice");
            org.robolectric.Shadows.shadowOf(choice).clickOnItem(0);
            assertEquals(event, pick.get());
            choice.dismiss();
            dialog.dismiss();
            new EventDialog(new Ui(activity), pick::set, () -> {});
            var second = ShadowAlertDialog.getLatestAlertDialog();
            assertFalse(((android.widget.Switch) find(second.getWindow().getDecorView(), event.label)).isChecked());
            second.dismiss();
        }
    }

    @Test public void pastedExportAcceptsIniAndRawButRejectsUid() {
        String key = "1234V" + "ABCD".repeat(25) + "=";
        assertEquals(key, IdentityStore.parseExport("  " + key + "\n"));
        assertEquals(key, IdentityStore.parseExport("\ufeff[Identity]\r\nidentity = \"" + key + "\"\r\nnickname=User"));
        assertThrows(IllegalArgumentException.class, () -> IdentityStore.parseExport("O6AeRnv+G5pI9LmNrl2jU/i10Zo="));
        assertThrows(IllegalArgumentException.class, () -> IdentityStore.parseExport(""));
    }

    @Test @Config(sdk = 29)
    public void transparentNavigationOnAndroidTenKeepsKeyboardSpace() {
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        Legal.accept(app);
        var session = new VoiceService();
        org.robolectric.Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
                new android.content.ComponentName(app, VoiceService.class), session.onBind(null));
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            var window = activity.getWindow();
            assertEquals(android.graphics.Color.TRANSPARENT, window.getNavigationBarColor());
            assertEquals(android.graphics.Color.TRANSPARENT, window.getNavigationBarDividerColor());
            assertFalse(window.isNavigationBarContrastEnforced());
            int flags = window.getDecorView().getSystemUiVisibility();
            assertTrue((flags & View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION) != 0);
            assertEquals(0, flags & View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
            android.view.ViewGroup root = activity.findViewById(android.R.id.content);
            var appRoot = (android.view.ViewGroup) root.getChildAt(0);
            var bars = android.graphics.Insets.of(0, 40, 0, 96);
            var builder = new android.view.WindowInsets.Builder().setStableInsets(bars);
            appRoot.dispatchApplyWindowInsets(builder.setSystemWindowInsets(bars).build());
            assertEquals(0, appRoot.getPaddingBottom());
            assertEquals(96, appRoot.getChildAt(0).getPaddingBottom());
            appRoot.dispatchApplyWindowInsets(builder.setSystemWindowInsets(
                    android.graphics.Insets.of(0, 40, 0, 640)).build());
            assertEquals(640, appRoot.getPaddingBottom());
            assertEquals(0, appRoot.getChildAt(0).getPaddingBottom());
        }
    }

    @Test @Config(sdk = {29, 35})
    public void statusAreaFollowsServerHeaderOnlyWhileConnected() throws Exception {
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        Legal.accept(app);
        VoiceService service = new VoiceService();
        org.robolectric.Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
                new android.content.ComponentName(app, VoiceService.class), service.onBind(null));
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            var activity = controller.get();
            await(() -> org.robolectric.util.ReflectionHelpers.getField(activity, "service") == service);
            android.view.ViewGroup content = activity.findViewById(android.R.id.content);
            var root = (android.view.ViewGroup) content.getChildAt(0);
            int sdk = android.os.Build.VERSION.SDK_INT;
            int top = 64;
            var bars = android.graphics.Insets.of(0, top, 0, 96);
            var builder = new android.view.WindowInsets.Builder();
            if (sdk >= 30) {
                builder.setInsets(android.view.WindowInsets.Type.statusBars(), android.graphics.Insets.of(0, top, 0, 0))
                        .setInsets(android.view.WindowInsets.Type.navigationBars(), android.graphics.Insets.of(0, 0, 0, 96));
            } else builder.setStableInsets(bars).setSystemWindowInsets(bars);
            var insets = builder.build();
            root.dispatchApplyWindowInsets(insets);
            assertEquals(Ui.BG, render(root, "homeStatus" + sdk, 780, 1580).getPixel(8, 10));
            org.robolectric.util.ReflectionHelpers.setField(service, "handle", 7L);
            service.status = "Подключение…";
            activity.refresh();
            root.dispatchApplyWindowInsets(insets);
            assertEquals(Ui.BG, render(root, "progressStatus" + sdk, 780, 1580).getPixel(8, 10));
            service.sound = new SoundSettings(activity.getSharedPreferences("voice", 0));
            service.rooms = new Rooms(new JSONObject("""
                    {"name":"Орбита","uid":"test","me":1,"room":1,"canTalk":true,
                     "channels":[{"id":1,"parent":0,"order":0,"name":"Лобби","locked":false,"codec":"OpusVoice"},
                       {"id":2,"parent":0,"order":1,"name":"Star Citizen","locked":false,"codec":"OpusVoice"},
                       {"id":3,"parent":0,"order":2,"name":"Флудилка","locked":false,"codec":"OpusVoice"}],
                     "clients":[{"id":1,"name":"Саша","channel":1,"db":20,"away":false,"deaf":false,"muted":false}]}
                    """));
            activity.refresh();
            root.dispatchApplyWindowInsets(insets);
            Bitmap connected = render(root, "serverStatus" + sdk, 780, 1580);
            assertEquals(top, root.getChildAt(0).getTop());
            assertEquals(Ui.PANEL, connected.getPixel(8, top + 4));
            for (int x : new int[]{0, 390, 779}) {
                assertEquals(Ui.PANEL, connected.getPixel(x, 0));
                assertEquals(Ui.PANEL, connected.getPixel(x, top - 1));
            }
            if (sdk < 35) assertEquals(Ui.PANEL, activity.getWindow().getStatusBarColor());
            service.rooms = null;
            org.robolectric.util.ReflectionHelpers.setField(service, "handle", 0L);
            activity.refresh();
            root.dispatchApplyWindowInsets(insets);
            Bitmap back = render(root, "backStatus" + sdk, 780, 1580);
            assertEquals(Ui.BG, back.getPixel(8, top - 1));
            assertNotEquals(Ui.BG, back.getPixel(8, 1579));
            if (sdk < 35) assertEquals(Ui.BG, activity.getWindow().getStatusBarColor());
        }
    }

    @Test public void loginAndSoundSettings() throws Exception {
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        Legal.accept(app);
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
            assertEquals(android.graphics.Color.TRANSPARENT, activity.getWindow().getNavigationBarColor());
            assertEquals(android.graphics.Color.TRANSPARENT, activity.getWindow().getNavigationBarDividerColor());
            assertFalse(activity.getWindow().isNavigationBarContrastEnforced());
            render(root, "empty");
            find(root, "Настройки").performClick();
            var homeSettings = ShadowAlertDialog.getLatestAlertDialog();
            View homeOptions = homeSettings.getWindow().getDecorView();
            await(() -> find(homeOptions, session.identityLabel) != null);
            assertNull(find(root, "ИДЕНТИФИКАТОР TEAMSPEAK", "Идентификатор TeamSpeak", session.identityLabel));
            View identity = (View) find(homeOptions, "Идентификатор TeamSpeak").getParent();
            assertTrue(identity.isEnabled());
            assertTrue(identity.performClick());
            assertNotNull(find(ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView(), "Из файла"));
            renderDialog(ShadowAlertDialog.getLatestAlertDialog(), "identityOptions");
            ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            var paste = ShadowAlertDialog.getLatestAlertDialog();
            var secret = (EditText) find(paste.getWindow().getDecorView(), "Ключ TeamSpeak");
            assertNotNull(secret.getTransformationMethod());
            assertFalse(secret.isSaveEnabled());
            secret.setText("[Identity]\nidentity=example");
            assertTrue(secret.getText().toString().contains("\n"));
            paste.dismiss();
            await(() -> secret.length() == 0);
            session.identityBusy = true;
            activity.refresh();
            assertFalse(identity.isEnabled());
            session.identityBusy = false;
            session.identityLabel = "Уровень 9  ·  O6AeRnv+G5pI9LmNrl2jU/i10Zo=";
            activity.refresh();
            assertTrue(identity.isEnabled());
            assertNotNull(find(homeOptions, session.identityLabel));
            homeSettings.dismiss();
            find(root, "Добавить сервер").performClick();
            assertNotNull(find(root, activity.getString(R.string.identity, session.identityLabel)));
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
            var editorRoot = (android.view.ViewGroup) ((android.view.ViewGroup) root).getChildAt(0);
            var editorScroll = (android.widget.ScrollView) editorRoot.getChildAt(0);
            var nav = new android.view.WindowInsets.Builder()
                    .setInsets(android.view.WindowInsets.Type.navigationBars(), android.graphics.Insets.of(0,0,0,96))
                    .setVisible(android.view.WindowInsets.Type.ime(), false).build();
            editorRoot.dispatchApplyWindowInsets(nav);
            render(editorRoot, "navEditor", 780, 1120);
            assertEquals(0, editorRoot.getPaddingBottom());
            assertEquals(96, editorScroll.getPaddingBottom());
            assertFalse(editorScroll.getClipToPadding());
            editorScroll.scrollTo(0, editorScroll.getChildAt(0).getHeight());
            Bitmap bottom = render(editorRoot, "navEditorEnd", 780, 1120);
            // The navigation tint must stay on the bottom edge after scrolling.
            assertEquals(Ui.BG, bottom.getPixel(8, 560));
            assertNotEquals(Ui.BG, bottom.getPixel(8, 1080));
            View join = find(editorRoot, "Сохранить и войти");
            int joinBottom = screenTop(join) - screenTop(editorRoot) + join.getHeight();
            assertTrue("Scrolled " + editorScroll.getScrollY() + ", button ends at " + joinBottom,
                    joinBottom <= 1120 - 96 && joinBottom > join.getHeight());
            find(root, "Сохранить").performClick();
            await(() -> find(root, "Мои серверы") != null);
            var book = new ServerBook(activity.getSharedPreferences("voice", 0));
            assertEquals(1, book.all().size());
            assertTrue(book.all().get(0).auto);
            String bannerUrl = "https://example.org/orbit.png";
            new ImageCache(activity).write(bannerUrl, sampleBanner());
            book.remember(book.all().get(0), new Rooms(new JSONObject("""
                    {"name":"Орбита","uid":"orbit","me":1,"room":1,"canTalk":true,"channels":[],"clients":[]}
                    """).put("banner", bannerUrl)));
            for (String tag : new String[]{"Лобби", "Ночная смена"}) {
                var p = new ServerBook.Profile();
                p.title = tag;
                p.address = (tag.equals("Лобби") ? "play" : "night") + ".example.org";
                p.nick = "Саша";
                book.save(null, p);
            }
            activity.refresh();
            assertNull(find(root, "При запуске"));
            assertNull(find(root, "ИДЕНТИФИКАТОР TEAMSPEAK", "Идентификатор TeamSpeak", session.identityLabel));
            View badge = find(root, "Автоподключение");
            assertNotNull(badge);
            View logo = (View) badge.getParent();
            View autoCard = (View) logo.getParent();
            View otherCard = (View) find(root, "Изменить Лобби").getParent();
            assertNull(find(otherCard, "Автоподключение"));
            assertTrue(autoCard.isClickable() && autoCard.isLongClickable());
            assertTrue(autoCard.getBackground() instanceof Artwork.Banner);
            await(() -> org.robolectric.util.ReflectionHelpers.getField(autoCard.getBackground(), "image") != null);
            render(root, "servers");
            assertEquals(otherCard.getHeight(), autoCard.getHeight());
            assertTrue(badge.getX() > 0 && badge.getX() + badge.getWidth() > logo.getWidth());
            assertTrue(badge.getY() > 0 && badge.getY() + badge.getHeight() > logo.getHeight());
            assertTrue(autoCard.performLongClick());
            await(() -> find(root, "Сохранить").isEnabled());
            assertTrue(find(root, activity.getString(R.string.identity, session.identityLabel)).isEnabled());
            find(root, "Сохранить").performClick();
            await(() -> find(root, "Мои серверы") != null);
            assertEquals(ImageCache.id(bannerUrl), book.all().get(0).bannerId);
            find(root, "Изменить Лобби").performClick();
            find(root, "Удалить сервер").performClick();
            ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            await(() -> book.all().size() == 2);
            assertNull(find(root, "Лобби"));
            find(root, "Настройки").performClick();
            assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing());
            var soundDialog = ShadowAlertDialog.getLatestAlertDialog();
            renderDialog(soundDialog, "soundOptions");
            View settings = soundDialog.getWindow().getDecorView();
            assertNotNull(find(settings, session.identityLabel));
            View events = find(settings, "События подключения");
            View sounds = find(settings, "Звуки событий");
            View rosterNotices = find(settings, "Вход и выход с сервера");
            var list = (android.widget.ScrollView) events.getParent().getParent();
            list.scrollTo(0, list.getChildAt(0).getHeight());
            renderDialog(soundDialog, "soundEvents");
            events.performClick();
            assertEquals(View.GONE, rosterNotices.getVisibility());
            assertEquals(View.VISIBLE, sounds.getVisibility());
            events.performClick();
            assertEquals(View.VISIBLE, rosterNotices.getVisibility());
            soundDialog.dismiss();
            session.status = "Подключение…";
            org.robolectric.util.ReflectionHelpers.setField(session, "handle", 7L);
            activity.refresh();
            render(root, "connecting");
            assertCentered(root, "Подключение…");
            session.rooms = new Rooms(new JSONObject("""
                {"name":"Орбита","uid":"test","me":1,"room":1,"canTalk":true,
                "channels":[{"id":1,"parent":0,"order":0,"name":"Лобби","locked":false,"codec":"OpusVoice"}],
                "clients":[]}
                """));
            session.sound = new SoundSettings(activity.getSharedPreferences("voice", 0));
            activity.refresh();
            find(root, "Настройки звука").performClick();
            var inCall = ShadowAlertDialog.getLatestAlertDialog();
            renderDialog(inCall, "connectedSettings");
            View inCallOptions = inCall.getWindow().getDecorView();
            assertNotNull(find(inCallOptions, "Звуки событий"));
            assertNotNull(find(inCallOptions, "О приложении"));
            assertNull(find(inCallOptions, "Идентификатор TeamSpeak", session.identityLabel));
            inCall.dismiss();
            find(root, "Комната").performClick();
            var appRoot = ((android.view.ViewGroup) root).getChildAt(0);
            View dock = find(root, "Управление голосом");
            appRoot.dispatchApplyWindowInsets(nav);
            render(appRoot, "navChat");
            assertEquals(0, appRoot.getPaddingBottom());
            assertEquals(96 + 16, appRoot.getHeight() - (screenTop(dock) - screenTop(appRoot) + dock.getHeight()));
            appRoot.dispatchApplyWindowInsets(new android.view.WindowInsets.Builder(nav).setVisible(android.view.WindowInsets.Type.ime(), true)
                    .setInsets(android.view.WindowInsets.Type.ime(), android.graphics.Insets.of(0,0,0,640)).build());
            render(appRoot, "imeChat");
            assertEquals(640, appRoot.getPaddingBottom());
            assertEquals(640 + 16, appRoot.getHeight() - (screenTop(dock) - screenTop(appRoot) + dock.getHeight()));
            assertTrue(screenTop(find(root, "Сообщение в комнату")) < screenTop(dock));
            appRoot.dispatchApplyWindowInsets(new android.view.WindowInsets.Builder(nav)
                    .setInsets(android.view.WindowInsets.Type.navigationBars(), android.graphics.Insets.of(0,0,0,48))
                    .build());
            render(appRoot, "gestureChat");
            assertEquals(0, appRoot.getPaddingBottom());
            assertEquals(48 + 16, appRoot.getHeight() - (screenTop(dock) - screenTop(appRoot) + dock.getHeight()));
            org.robolectric.util.ReflectionHelpers.setField(session, "handle", 0L);
        }
    }

    @Test public void roomTreeCollapsesAndWhisperIsExplicit() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = controller.get();
            VoiceService session = new VoiceService();
            var initial = activity.getSharedPreferences("test", 0);
            assertEquals(VoiceGate.VOICE, new SoundSettings(initial).mode);
            initial.edit().putInt("mode", VoiceGate.PTT).apply();
            session.sound = new SoundSettings(initial);
            assertEquals(VoiceGate.PTT, session.sound.mode);
            session.rooms = new Rooms(new JSONObject("""
                {"type":"state","name":"Орбита","uid":"test","me":1,"room":1,"canTalk":true,
                "channels":[
                {"id":1,"parent":0,"order":0,"name":"Star Citizen","icon":1896493875,"locked":false,"codec":"OpusVoice"},
                {"id":2,"parent":1,"order":0,"name":"Эскадрилья","locked":true,"codec":"OpusVoice"},
                {"id":3,"parent":0,"order":1,"name":"The Elder Scrolls Online","locked":false,"codec":"OpusVoice"},
                {"id":4,"parent":0,"order":3,"name":"Ночная смена","locked":false,"codec":"OpusVoice"},
                {"id":5,"parent":0,"order":4,"name":"Таверна","locked":false,"codec":"OpusVoice"},
                {"id":6,"parent":0,"order":5,"name":"Флудилка","locked":false,"codec":"OpusVoice"}],
                "clients":[
                {"id":1,"db":10,"channel":1,"name":"Саша","badges":"overwolf=0:badges=0005232e-538e-4cb2-93b6-d7d83e873829","icons":[{"id":300,"name":"Server Admin"}],"muted":false,"deaf":false,"away":false},
                {"id":3,"db":30,"channel":1,"name":"Феликс","avatar":"demo-avatar","muted":false,"deaf":false,"away":true,"awayText":"На обеде"},
                {"id":4,"db":40,"channel":2,"name":"Алина","muted":false,"deaf":false,"away":false},
                {"id":2,"db":20,"channel":1,"name":"Кирилл","muted":false,"deaf":false,"away":false}]}
                """));
            session.audio = new AudioEngine(activity, 0, message -> fail(message));
            session.audio.route = new AudioEngine.Route(0, 1, true, false, false);
            session.muted = true;
            session.speakers.add(2);
            for (int i = 0; i < 36; i++) session.network.accept(new JSONObject()
                    .put("incoming", i == 17 ? 1.4 : 0).put("outgoing", 0)
                    .put("ping", 32 + i % 7).put("deviation", 1.3).put("idle", 148));
            Bitmap portrait = Bitmap.createBitmap(96,96,Bitmap.Config.ARGB_8888);
            portrait.eraseColor(Ui.ACTIVE);
            new Ui(activity).icon(R.drawable.layers, Ui.ACCENT, 48).draw(new Canvas(portrait));
            new ImageCache(activity).write("avatar:test:demo-avatar", portrait);
            var channelIcon = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
            new Ui(activity).icon(R.drawable.layers, Ui.ACCENT, 24).draw(new Canvas(channelIcon));
            new ImageCache(activity).write("avatar:test:icon:1896493875", channelIcon);
            String uuid = "0005232e-538e-4cb2-93b6-d7d83e873829";
            String base = "https://badges-content.teamspeak.com/" + uuid;
            assertEquals("Example", BadgeCatalog.parse((base + "/Example\"").getBytes()).get(uuid));
            assertTrue(BadgeCatalog.parse((base + "/../escape\"").getBytes()).isEmpty());
            Bitmap badge = BadgeCatalog.render(("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24'>"
                    + "<circle cx='12' cy='12' r='11' fill='#46e5a1'/><circle cx='12' cy='12' r='7' fill='#173e68'/>"
                    + "<path d='M6 13L10 17L18 8' fill='none' stroke='white' stroke-width='2'/></svg>").getBytes());
            assertNotEquals(0, badge.getPixel(36, 36));
            new ImageCache(activity).write("ts-badge:" + uuid, badge);
            var source = new java.io.ByteArrayOutputStream();
            Bitmap.createBitmap(640, 512, Bitmap.Config.ARGB_8888)
                    .compress(Bitmap.CompressFormat.PNG, 100, source);
            byte[] jpeg = Artwork.profileImage(new java.io.ByteArrayInputStream(source.toByteArray()));
            assertTrue(jpeg.length <= 16384);
            var resized = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
            assertEquals(128, resized.getWidth());
            assertEquals(128, resized.getHeight());
            ChannelPanel panel = new ChannelPanel(new Ui(activity), session, () -> {}, scope -> {});
            activity.setContentView(panel.body);
            panel.refresh();
            render(panel.body, "ready");
            AvatarView away = (AvatarView)find(panel.body, "Отошёл · На обеде");
            await(away::hasImage);
            await(() -> find(panel.body, "Иконка канала «Star Citizen»").isShown());
            await(() -> find(panel.body, "Значок TeamSpeak").isShown());
            assertNotNull(find(panel.body, "Server Admin"));
            assertNotNull(find(panel.body, "Микрофон выключен"));
            Bitmap icon = Bitmap.createBitmap(80, 72, Bitmap.Config.ARGB_8888);
            away.draw(new Canvas(icon));
            boolean whiteLetter = false;
            for (int x = 40; x < 72; x++) for (int y = 41; y < 57; y++) {
                if (android.graphics.Color.red(icon.getPixel(x,y)) > 200) whiteLetter = true;
            }
            assertTrue("AFK badge must contain readable text", whiteLetter);
            render(panel.body, "channels");
            session.muted = false;
            panel.refresh();
            render(panel.body, "channelsLive");
            ListView tree = (ListView) ((DockLayout) panel.body.getChildAt(2)).getChildAt(0);
            assertEquals(9, tree.getCount());
            assertNull(find(tree, "Алина"));
            View squad = (View) find(tree, "Эскадрилья").getParent();
            find(squad, "Развернуть").performClick();
            panel.refresh();
            render(panel.body, "expanded");
            assertEquals(10, tree.getCount());
            assertNotNull(find(tree, "Алина"));
            assertNotNull(find(tree, "Отошёл · На обеде"));
            ((View) find(tree, "Кирилл").getParent()).performClick();
            var volumeDialog = ShadowAlertDialog.getLatestAlertDialog();
            View participant = volumeDialog.getWindow().getDecorView();
            var mutePeer = (android.widget.Switch) find(participant, "Заглушить для меня");
            var userVolume = (android.widget.SeekBar) find(participant, "Громкость участника");
            assertEquals(100, userVolume.getProgress());
            userVolume.setProgress(65);
            mutePeer.performClick();
            assertFalse(userVolume.isEnabled());
            var levels = new ParticipantAudio(activity);
            assertEquals(0, levels.levels().getInt("test:db-20"));
            assertEquals(65, levels.percent("test:db-20"));
            assertEquals(100, levels.effective("other:db-20"));
            mutePeer.performClick();
            assertEquals(65, levels.effective("test:db-20"));
            renderDialog(volumeDialog, "volumes");
            find(participant, "Сбросить до 100%").performClick();
            assertEquals(0, levels.levels().length());
            find(participant, "Добавить в чёрный список").performClick();
            var editBlock = ShadowAlertDialog.getLatestAlertDialog();
            View editor = editBlock.getWindow().getDecorView();
            renderDialog(editBlock, "blockEditor");
            for (String item : new String[]{"Голос в комнате", "Шёпот", "Сообщения", "Толчки"})
                assertTrue(((android.widget.Switch) find(editor, item)).isChecked());
            find(editor, "Голос в комнате").performClick();
            editBlock.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            var savedBlocks = new BlockList(activity);
            assertEquals(BlockList.ALL ^ BlockList.VOICE, savedBlocks.mask("test:db-20"));
            assertEquals(BlockList.WHISPER, savedBlocks.audio().getInt("test:db-20"));
            assertEquals(0, savedBlocks.mask("other:db-20"));
            render(panel.body, "blockedPeer");
            assertNotNull(find(panel.body, "Чёрный список. Шёпот · Сообщения · Толчки"));
            BlockDialog.show(new Ui(activity), session);
            var allBlocks = ShadowAlertDialog.getLatestAlertDialog();
            View blockList = allBlocks.getWindow().getDecorView();
            renderDialog(allBlocks, "blockList");
            ((View) find(blockList, "Кирилл").getParent()).performClick();
            var changeBlock = ShadowAlertDialog.getLatestAlertDialog();
            assertFalse(((android.widget.Switch) find(changeBlock.getWindow().getDecorView(),
                    "Голос в комнате")).isChecked());
            find(changeBlock.getWindow().getDecorView(), "Снять блокировку").performClick();
            assertTrue(savedBlocks.entries().isEmpty());
            assertNotNull(find(blockList, "Список пуст"));
            allBlocks.dismiss();
            render(panel.body, "volumeClosed");
            int heightWithButton = tree.getHeight() - tree.getPaddingBottom();
            View talk = find(panel.body, "Удерживайте, чтобы говорить");
            assertTrue(talk.isShown());
            View dock = find(panel.body, "Управление голосом");
            assertEquals(talk.getWidth(), dock.getWidth());
            assertEquals(talk.getHeight(), dock.getHeight());
            assertTrue(talk.getBottom() < dock.getTop());
            View exit = find(panel.body, "Отключиться");
            assertSame(panel.body.getChildAt(0), exit.getParent());
            assertTrue(exit.isClickable());
            var prefs = activity.getSharedPreferences("test", 0);
            prefs.edit().putInt("mode", VoiceGate.VOICE).apply();
            session.sound = new SoundSettings(prefs);
            panel.refresh();
            render(panel.body, "voiceChannels");
            assertEquals(View.GONE, talk.getVisibility());
            assertTrue(tree.getHeight() - tree.getPaddingBottom() >= heightWithButton + talk.getHeight());
            assertNull(find(panel.body, "Уровень микрофона"));
            assertTrue(find(panel.body, "Профиль").isShown());
            find(panel.body, "Профиль").performClick();
            var profileDialog = ShadowAlertDialog.getLatestAlertDialog();
            View page = profileDialog.getWindow().getDecorView();
            find(page, "В сети").performClick();
            EditText reason = (EditText) find(page, "Причина отсутствия");
            assertEquals(View.VISIBLE, reason.getVisibility());
            reason.setText("На обеде");
            renderDialog(profileDialog, "profile");
            profileDialog.dismiss();
            prefs.edit().putInt("mode", VoiceGate.OPEN).apply();
            session.sound = new SoundSettings(prefs);
            panel.refresh();
            assertEquals(View.GONE, talk.getVisibility());
            prefs.edit().putInt("mode", VoiceGate.VOICE).apply();
            session.sound = new SoundSettings(prefs);
            panel.refresh();
            assertTrue(exit.isShown());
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
            assertTrue(find(panel.body, "Удерживайте для шёпота").isShown());
            assertEquals(View.GONE, talk.getVisibility());
            session.whisper = null;
            session.muted = true;
            panel.refresh();
            assertEquals(View.GONE, talk.getVisibility());
            assertTrue(find(panel.body, "Включить микрофон").isShown());
            session.muted = false;
            session.rooms = new Rooms(new JSONObject("""
                {"name":"Орбита","uid":"test","me":1,"room":1,"canTalk":false,
                 "channels":[{"id":1,"parent":0,"order":0,"name":"Лобби","locked":false,"codec":"OpusVoice"}],
                 "clients":[]}
                """));
            panel.refresh();
            find(panel.body, "Комната").performClick();
            assertTrue(find(panel.body, "Нет права говорить  ·  Лобби").isShown());
            assertEquals(View.GONE, talk.getVisibility());
            session.muted = true;
            panel.refresh();
            render(panel.body, "emptyChat");
            assertNull(find(panel.body, "Нет права говорить  ·  Лобби"));
            assertCentered(panel.body, "Пока нет сообщений");
            find(panel.body, "Сервер").performClick();
            render(panel.body, "emptyServerChat");
            assertCentered(panel.body, "Пока нет сообщений");
        }
    }

    @Test public void controlsClearNavigationAndLastChannelRemainsReachable() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = controller.get();
            VoiceService service = new VoiceService();
            var state = new JSONObject("""
                {"name":"Орбита","uid":"test","me":1,"room":1,"canTalk":true,
                "channels":[],"clients":[{"id":1,"db":10,"channel":1,"name":"Саша",
                "muted":false,"deaf":false,"away":false}]}
                """);
            String[] names = {"Флудилка", "Star Citizen", "Space Marine 2", "The Elder Scrolls Online",
                    "Аллоды", "Helldivers 2", "Кают-компания", "Отряд Альфа", "Отряд Бета",
                    "Эскадрилья", "Арена", "Команда 1", "Команда 2", "Музыка", "Отошёл"};
            for (int i = 0; i < names.length; i++) {
                state.getJSONArray("channels").put(new JSONObject().put("id", i + 1).put("order", i)
                        .put("parent", 0).put("name", names[i]).put("locked", false).put("codec", "OpusVoice"));
            }
            service.rooms = new Rooms(state);
            service.sound = new SoundSettings(activity.getSharedPreferences("test", 0));
            service.audio = new AudioEngine(activity, 0, message -> fail(message));
            service.audio.route = new AudioEngine.Route(0, 1, true, false, false);
            var panel = new ChannelPanel(new Ui(activity), service, () -> {}, scope -> {});
            activity.setContentView(panel.body);
            panel.refresh();
            panel.navigationInset(96);
            Bitmap image = render(panel.body, "dock", 780, 1580);
            // The navigation buttons are drawn by SystemUI. Check the actual list behind them.
            View behind = find(panel.body, "Эскадрилья");
            int top = screenTop(behind) - screenTop(panel.body);
            assertTrue(top + behind.getHeight() / 2 >= image.getHeight() - 96);
            int brightest = 0, darkest = 255;
            for (int y = image.getHeight() - 76; y < image.getHeight() - 20; y++) {
                for (int x = 56; x < 280; x++) {
                    int green = android.graphics.Color.green(image.getPixel(x, y));
                    brightest = Math.max(brightest, green);
                    darkest = Math.min(darkest, green);
                }
            }
            assertTrue("A dimmed row must show through under the system buttons: " + (brightest - darkest),
                    brightest - darkest >= 32);
            assertTrue("System buttons need a dark backdrop", brightest < 145);
            View dock = find(panel.body, "Управление голосом");
            assertEquals(96 + 16, panel.body.getHeight() - (screenTop(dock) - screenTop(panel.body) + dock.getHeight()));
            var tree = (ListView) ((DockLayout) panel.body.getChildAt(2)).getChildAt(0);
            assertTrue(tree.canScrollVertically(1));
            tree.setSelection(tree.getCount() - 1);
            render(panel.body, "dockEnd");
            View last = find(tree, "Отошёл");
            assertTrue(screenTop(last) + last.getHeight() < screenTop(dock));
        }
    }

    @Test public void chatTabsSendToTheIntendedDestination() throws Exception {
        try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = controller.get();
            VoiceService service = new VoiceService();
            service.rooms = new Rooms(new JSONObject("""
                {"name":"Орбита","uid":"test","me":1,"room":7,"canTalk":true,
                "channels":[{"id":7,"parent":0,"order":0,"name":"Star Citizen","locked":false,"codec":"OpusVoice"}],
                "clients":[
                  {"id":1,"db":10,"channel":7,"name":"Саша","uid":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","muted":false,"deaf":false,"away":false},
                  {"id":2,"db":20,"channel":7,"name":"Кирилл","muted":false,"deaf":false,"away":false},
                  {"id":3,"db":30,"channel":7,"name":"Феликс","muted":false,"deaf":false,"away":false}]}
                """));
            activity.getSharedPreferences("test", 0).edit().putInt("mode", VoiceGate.PTT).apply();
            service.sound = new SoundSettings(activity.getSharedPreferences("test", 0));
            service.audio = new AudioEngine(activity, 0, message -> fail(message));
            service.audio.route = new AudioEngine.Route(0, 7, true, false, false);
            var log = service.chats;
            log.receive(0, "Кирилл", "Кто сегодня в игре?");
            log.receive(7, "Кирилл", "Собираемся на станции?");
            log.result(log.outgoing(7, "Да, вылетаю через пять минут."), "", false);
            log.receive(7, "Феликс", "Я на месте. Подожду у ангара.");
            log.receive(0, "Феликс", "Мы в Star Citizen. Заходи!");
            log.result(log.outgoing(0, "Я тоже в комнате."), "", false);
            var panel = new ChannelPanel(new Ui(activity), service, () -> {}, scope -> {});
            activity.setContentView(panel.body);
            panel.refresh();
            render(panel.body, "chatTabs");
            int tabY = screenTop(find(panel.body, "Каналы"));
            int tabWidth = find(panel.body, "Каналы").getWidth();
            assertTrue(screenTop(find(panel.body, "Орбита")) > tabY);
            for (String title : new String[]{"Каналы", "Комната", "Сервер"}) {
                var button = (android.view.ViewGroup) find(panel.body, title);
                assertEquals(tabWidth, button.getWidth(), 1);
                var label = (TextView) button.getChildAt(0);
                assertEquals(title, label.getText().toString());
                assertTrue(title, label.getWidth() > 90 && label.getHeight() >= 32);
                assertEquals(0, label.getLayout().getEllipsisCount(0));
                Bitmap caption = Bitmap.createBitmap(label.getWidth(), label.getHeight(), Bitmap.Config.ARGB_8888);
                label.draw(new Canvas(caption));
                int pixels = 0;
                for (int x = 0; x < caption.getWidth(); x++) for (int y = 0; y < caption.getHeight(); y++) {
                    if (android.graphics.Color.alpha(caption.getPixel(x, y)) > 128) pixels++;
                }
                assertTrue(title + " must be visible", pixels > 50);
            }
            find(panel.body, "Комната").performClick();
            render(panel.body, "roomChat");
            assertEquals(tabY, screenTop(find(panel.body, "Каналы")));
            assertTrue(find(panel.body, "Собираемся на станции?").getWidth() > 200);
            assertNull(find(panel.body, "Кто сегодня в игре?"));
            View talk = find(panel.body, "Удерживайте, чтобы говорить");
            assertTrue(talk.isShown());
            var prefs = activity.getSharedPreferences("test", 0);
            prefs.edit().putInt("mode", VoiceGate.VOICE).apply();
            service.sound = new SoundSettings(prefs);
            panel.refresh();
            org.robolectric.util.ReflectionHelpers.setField(service.audio, "speechUntil", Long.MAX_VALUE);
            panel.meter();
            assertTrue(find(panel.body, "Выключить микрофон").isActivated());
            render(panel.body, "voiceChat");
            View last = find(panel.body, "Я на месте. Подожду у ангара.");
            assertTrue(screenTop(last) + last.getHeight() < screenTop(find(panel.body, "Сообщение в комнату")));
            org.robolectric.util.ReflectionHelpers.setField(service.audio, "speechUntil", 0L);
            panel.meter();
            assertFalse(find(panel.body, "Выключить микрофон").isActivated());
            find(panel.body, "История чата").performClick();
            var history = ShadowAlertDialog.getLatestAlertDialog();
            var content = history.getWindow().getDecorView();
            assertNotNull(find(content, "Мой UID на сервере"));
            render((View) find(content, "UID бота").getParent(), "historyDialog", 670, 1240);
            ((EditText) find(content, "UID бота")).setText("incorrect");
            history.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            assertTrue(history.isShowing());
            history.dismiss();
            assertEquals(View.GONE, talk.getVisibility());
            assertTrue(find(panel.body, "Отключиться").isShown());
            assertEquals(0, log.conversation(7).unread);
            assertEquals(2, log.conversation(0).unread);
            EditText field = (EditText) find(panel.body, "Сообщение в комнату");
            render(panel.body, "smallChat", 640, 860);
            assertTrue(field.getHeight() >= 96);
            assertTrue(find(panel.body, "Отключиться").getRight() <= 640);
            prefs.edit().putInt("mode", VoiceGate.PTT).apply();
            service.sound = new SoundSettings(prefs);
            panel.refresh();
            assertTrue(talk.isShown());
            field.setText("Привет");
            find(panel.body, "Сервер").performClick();
            render(panel.body, "serverChat");
            assertNotNull(find(panel.body, "Кто сегодня в игре?"));
            assertNull(find(panel.body, "Собираемся на станции?"));
            assertEquals("", field.getText().toString());
            assertEquals(0, log.conversation(0).unread);
            find(panel.body, "Комната").performClick();
            assertEquals("Привет", field.getText().toString());
            assertTrue(panel.closeChat());
            assertFalse(panel.closeChat());
            panel.showChat(20);
            assertFalse(panel.reading(20));
            panel.showChat(7);
            assertTrue(panel.reading(7));
            panel.showChat(0);
            assertTrue(panel.reading(0));
            panel.closeChat();

            var chat = new ChatPanel(new Ui(activity), log, (channel, text) -> {
                long serial = log.outgoing(channel, text);
                log.result(serial, channel == 0 ? "Нет прав" : "", false);
                return true;
            }, shown -> {});
            chat.bind(service.rooms);
            find(chat.tabs, "Комната").performClick();
            find(chat.body, "Отправить").performClick();
            assertEquals("Привет", log.conversation(7).messages.get(3).text);
            assertEquals("", log.conversation(7).draft);
            find(chat.tabs, "Сервер").performClick();
            EditText server = (EditText) find(chat.body, "Сообщение серверу");
            server.setText("Добрый вечер");
            find(chat.body, "Отправить").performClick();
            assertTrue(log.conversation(0).messages.get(3).failed());
            render(chat.body, "failedChat");
            find(chat.body, "Нет прав · Вернуть текст").performClick();
            assertEquals("Добрый вечер", server.getText().toString());
            find(chat.tabs, "Комната").performClick();
            server.setText("Только участникам");
            chat.bind(new Rooms(new JSONObject("""
                {"name":"Орбита","uid":"test","me":1,"room":8,"canTalk":true,"channels":[],"clients":[]}
                """)));
            assertFalse(chat.open());
            assertEquals("Только участникам", log.conversation(7).draft);
            assertEquals("", log.conversation(8).draft);
            find(chat.tabs, "Сервер").performClick();
            log.clear();
            chat.bind(service.rooms);
            assertFalse(chat.open());
            assertEquals("", server.getText().toString());
        }
    }

    // Test image with light and dark areas to check header contrast. Never packaged in the app.
    static Bitmap sampleBanner() {
        var image = Bitmap.createBitmap(1000, 240, Bitmap.Config.ARGB_8888);
        var canvas = new Canvas(image);
        var paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new android.graphics.RadialGradient(635, 96, 490,
                new int[]{0xffb1edff, 0xff356cb7, 0xff242058, 0xff080d23},
                new float[]{0, .17f, .56f, 1}, android.graphics.Shader.TileMode.CLAMP));
        canvas.drawPaint(paint);
        paint.setShader(null);
        paint.setColor(0x99ffffff);
        var random = new java.util.Random(42);
        for (int i = 0; i < 160; i++)
            canvas.drawCircle(random.nextInt(1000), random.nextInt(240), random.nextFloat() * 1.5f, paint);
        paint.setShader(new android.graphics.RadialGradient(818, 365, 326,
                new int[]{0xff050920, 0xff111c46, 0xff2262a6, 0xffbdefff},
                new float[]{0, .86f, .98f, 1}, android.graphics.Shader.TileMode.CLAMP));
        canvas.drawCircle(818, 365, 326, paint);
        return image;
    }

    private static int screenTop(View view) {
        int[] location = new int[2];
        view.getLocationInWindow(location);
        return location[1];
    }

    private static void assertCentered(View root, String text) {
        TextView label = (TextView) find(root, text);
        assertTrue(label.isShown());
        int[] pos = new int[2];
        label.getLocationInWindow(pos);
        int center = pos[0] + label.getPaddingLeft()
                + Math.round((label.getLayout().getLineLeft(0) + label.getLayout().getLineRight(0)) / 2);
        assertEquals(text, root.getWidth() / 2, center, 2);
    }

    static View find(View root, String... labels) {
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

    private static void renderDialog(android.app.AlertDialog dialog, String name) throws Exception {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        View view = dialog.getWindow().getDecorView();
        view.measure(View.MeasureSpec.makeMeasureSpec(710, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1370, View.MeasureSpec.AT_MOST));
        render(view, name, 710, view.getMeasuredHeight());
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

    static Bitmap render(View view, String name, int w, int h) throws Exception {
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, w, h);
        Bitmap image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        image.eraseColor(Ui.BG);
        view.draw(new Canvas(image));
        String folder = System.getProperty("testScreens");
        if (folder != null && name != null) try (var stream = new FileOutputStream(folder + name + ".png")) {
            image.compress(Bitmap.CompressFormat.PNG, 100, stream);
        }
        return image;
    }
}
