# REYZO v2.7.0 — Handoff & Progress Tracker

- **Branch:** `cleanup/restructure`
- **Previous Version:** `v2.6.0` (`af14dd4`)
- **Current Version:** `v2.7.0` (`versionCode = 17`)
- **APK Size:** `9.7 MB` (`isMinifyEnabled = false`)
- **APK SHA-256:** `8c382864c81eba34753b8af5718ae5bab693d6dbc34982d8e1d8a87b5a23dc1c`
- **Direct APK Link:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/raw/v2.7.0/REYZO-v2.7.0.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v2.7.0
- **Last Updated:** 2026-12-24

## Checklist (REYZO v2.7.0) — ALL COMPLETED ✅
- [x] **Task 1:** مؤشرات الدردشة والصوت داخل الغرفة (من يكتب الآن عبر `USER_TYPING`، اسم وصورة كاتب الرسالة على كل الفقاعات، ومن يتكلم صوتياً داخل الدردشة وعلى حلقات المشاركين).
- [x] **Task 2:** وضع ملء الشاشة الكامل عند قلب الهاتف داخل الغرفة (إخفاء كامل للرأس والمشاركين والدردشة وشريط النظام والهوامش مع دعم الشاشات ذات النوتش) + تنبيه دردشة صغير عائم غير مزعج يختفي تلقائياً عند وصول رسالة جديدة.
- [x] **Task 3:** عند فتح غرفة من داخل فيلم/مسلسل أو قناة مباشرة تُسمّى باسم المستخدم (`غرفة <الاسم>`) مع تمرير `userHandle` الحقيقي بدلاً من اسم الفيلم/القناة.
- [x] **Task 4:** إصلاح واجهة الأصدقاء (`FriendsBottomSheet`) لتفتح بكامل ارتفاعها (`84%`، `STATE_EXPANDED` + `skipCollapsed = true`) من المرة الأولى بدلاً من نصف الشاشة.
- [x] **Task 5:** قفل واجهة المشاهدة الجماعية للزوار (Guest) مع شاشة قفل زجاجية أنيقة وزر «تسجيل الدخول / إنشاء حساب» وحماية كل نقاط الدخول (التبويب، الروابط المباشرة، الأفلام، والقنوات).
- [x] **Task 6:** توسيع وتحسين واجهة تسجيل الخروج (`Logout Sheet`) وجميع نوافذ الإعدادات السفلية بعرض الشاشة الكامل وتصميم متوازن ومترجم (AR/FR/EN).
- [x] **Task 7:** إعادة تصميم شاشة استعادة كلمة السر (`showForgotPasswordBottomSheet`) وإصلاح ثغرة كشف كلمة السر الفادحة نهائياً، مع تدفق آمن من خطوتين (إرسال رمز تحقق من 6 أرقام + رابط إلى البريد عبر `/auth/forgot-password` و`/auth/reset-password` في Worker مع صلاحية 10 دقائق وحد محاولات).
- [x] **Task 8:** استبدال منتقي حساب Google القديم (`AccountPicker` / `AccountManager`) بـ **Android Credential Manager** الحديث (`androidx.credentials` + `googleid` عبر `GoogleCredentialAuthHelper`) لكل من تسجيل الدخول وإنشاء الحساب، مع `GOOGLE_WEB_CLIENT_ID` من `secrets.properties` (بدون اختراع أي ID) ومعالجة حالات الإلغاء/عدم وجود حساب/الأخطاء.
- [x] **Task 9:** رفع الإصدار إلى `v2.7.0` (`versionCode = 17`)، بناء الـ APK بنجاح (`BUILD SUCCESSFUL`)، ورفعه على GitHub Releases (`v2.7.0`).

## Next Steps (External Configuration Required)
1. **Google Cloud / Firebase (لتفعيل نافذة Google Sign-In الحديثة فعلياً):**
   - إضافة `GOOGLE_WEB_CLIENT_ID=<your_web_client_id>` في `secrets.properties` (من OAuth 2.0 Web Client ID في Google Cloud / Firebase) ثم إعادة البناء.
   - تسجيل `package name` (`com.primeott.app`) وبصمات **SHA-1** (Debug + Release + Play App Signing) في Google Cloud / Firebase.
2. **Cloudflare Worker (لتفعيل إرسال بريد رمز التحقق لاستعادة كلمة السر):**
   - نشر التحديث الجديد لـ `prime_social_worker.js` (و/أو `cloudflare_worker.js`) عبر Wrangler وإضافة سر `RESEND_API_KEY` (أو `BREVO_API_KEY`) و`EMAIL_FROM`.

---

## Architecture Audit & Unified Cloud Plan (بانتظار موافقة المالك قبل التنفيذ)

### 1. الوضع الحالي للتخزين والخدمات (فحص v2.7.0)
- **لا يوجد Supabase ولا Firebase في المشروع حالياً.**
- **خادم 1 (`prime-ott-panel.prime-ott-stream.workers.dev` — `cloudflare_worker.js` + `wrangler.toml`):**
  - يستخدم `ROYAL_KV` لتخزين `user:<email>` و`user:<username>` (كلمات السر كنص صريح بدون Hashing) و`reset_otp:<email>`، إضافة لمسارات قديمة مكررة للأصدقاء والغرف (`social:*`, `presence:*`, `/rooms/*`, `/voice/*`).
  - **تحذير:** النسخة المنشورة فعلياً على `prime-ott-panel` تحوي أيضاً `/api/app/config`, `/api/app/activate`, `/api/v2/catalog`, `/api/v2/subtitles`, `/api/v2/vod-stream` وغير موجودة داخل `cloudflare_worker.js` في المستودع.
- **خادم 2 (`prime-ott-friends.adilougm.workers.dev` — `prime_social_worker.js` بدون `wrangler.toml`):**
  - `PRIME_SOCIAL_KV`: يخزن `social:<user>`, `presence:<user>` (TTL 180s), `email_map:<email>`, `avatar:<user>` (Base64 حتى 45KB), `reset_otp:<email>`.
  - Durable Object `ROOM_HUB` (`RoomHubDO`): سجل الغرف العالمي `__ROOMS_REGISTRY__` (`room:<CODE>` + المشاركون + آخر 60 رسالة) + WebSocket لحظي لكل غرفة (صوت 8kHz u-law + مزامنة + دردشة + كتابة).
- **التخزين المحلي على الأندرويد:**
  - 6 ملفات `SharedPreferences` متفرقة (`royal_auth_prefs`, `prime_ott_secure_prefs`, `prime_ott_prefs`, `watch_together_prefs`, `reyzo_friends_cache`, `prime_sub_style_prefs`) + ملفات `reyzo_avatar_<key>.jpg` في `filesDir`.
- **APIs خارجية:** TMDB (قراءة الكتالوج)، Xtream/Panel (القنوات)، مزوّدو VOD والترجمة (`sub.wyzie.ru`, `opensubtitles-v3.strem.io`)، وResend/Brevo (مجهّز في الكود للبريد ولم يُربط بعد).

### 2. المخاطر والتشتت الحقيقي في الوضع الحالي
- **استنزاف حد Cloudflare KV المجاني (`1,000 كتابة/يوم`):** `/friends/heartbeat` يكتب مرتين في KV (`presence:*` + `email_map:*`) كل 20 ثانية في `MainActivity` وكل 8 ثوانٍ داخل `WatchRoomActivity` (~900 كتابة/ساعة لمستخدم واحد داخل غرفة -> 2-3 مستخدمين ينهون الحصة اليومية كاملة في أقل من 30 دقيقة!).
- **انقسام وتكرار على حسابين Cloudflare مختلفين:** `prime-ott-panel` مقابل `prime-ott-friends` مع تداخل مسارات واضطرار `prime_social_worker.js` لمخاطبة `prime-ott-panel` عبر HTTP.
- **مخاطر أمنية:** كلمات سر نص صريح في KV و`royal_auth_prefs`، وغياب JWT لحماية `/user/profile` و`/friends/*` و`/user/avatar`.

### 3. الخطة الموصى بها (بنية موحدة ونظيفة على حساب Cloudflare واحد)
- **نُبقي ونوحّد على:**
  1. **Cloudflare Worker واحد موحد** بملف `wrangler.toml` نظيف (يضم Auth + Friends + Watch Rooms + App Config/Catalog).
  2. **Cloudflare D1 (SQLite — مجاني: 100,000 كتابة/يوم، 5 مليون قراءة/يوم، 5GB):** للمستخدمين (بكلمات سر مشفّرة PBKDF2/SHA-256 + جلسات JWT)، الأصدقاء والطلبات والدعوات، رموز OTP، وإعدادات التطبيق/الكتالوج.
  3. **Cloudflare Durable Object (`RoomHubDO`):** للغرف النشطة، **حالة الأونلاين (Presence) في الذاكرة بدلاً من KV (0 كتابات KV)**، وبث WebSocket للصوت والدردشة والمزامنة.
  4. **Cloudflare R2 (مجاني 10GB بدون رسوم نقل) — أو D1 مؤقتاً:** لصور البروفايل (`avatars/<userId>.jpg`) برابط مباشر بدلاً من Base64 داخل KV.
  5. **Google Cloud OAuth (Web + Android Client)** لـ Credential Manager + **Resend أو Brevo** لإيميل رمز التحقق فقط.
- **نستغني عن:** KV للـ Presence والمستخدمين، ازدواجية الـ 2 Workers، إضافة Supabase أو Firebase، وتخزين كلمات السر محلياً في `registered_users`.

### 4. قائمة المفاتيح والمتغيرات عند الانتقال لحسابات نظيفة
- **داخل Android (`secrets.properties` — غير مرفوع على Git):**
  - `API_BASE_URL`, `SOCIAL_API_URL` (رابط الـ Worker الموحد الجديد)
  - `GOOGLE_WEB_CLIENT_ID` (من Google Cloud OAuth Web Client)
  - `TMDB_API_KEY`, `TMDB_API_KEY_ALT`
  - (اختياري للنشر) `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`
- **على Cloudflare Worker (`wrangler secret put` / Dashboard Secrets):**
  - `JWT_SECRET`, `GOOGLE_WEB_CLIENT_ID`, `RESEND_API_KEY` (أو `BREVO_API_KEY`), `EMAIL_FROM`
- **للنشر فقط (خارج الكود):** `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ACCOUNT_ID`
- **في Google Cloud Console:** Package `com.primeott.app` + Android SHA-1 (Debug / Release / Play App Signing) + Web Client ID.

---

## REYZO v2.8.0 — Unified Backend Migration (`reyzo-api`) — ALL COMPLETED ✅
- **Current Version:** `v2.8.0` (`versionCode = 18`)
- **Live Worker URL:** `https://reyzo-api.reyzo-app.workers.dev`
- **D1 Database:** `reyzo-db` (`69ae347a-aeb4-494e-bbcb-761a74681832`, region `WEUR`)
- **Panel Catalog Worker (kept temporarily for `/api/app/config`, `/api/v2/*`):** `https://prime-ott-panel.prime-ott-stream.workers.dev`
- **APK Size:** `9.7 MB` (`isMinifyEnabled = false`)
- **APK SHA-256:** `8f117b01cae3f38ca5130577f98b213951bf39639fc9b464e93d217dd248e000`
- **Direct APK Link:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/raw/v2.8.0/REYZO-v2.8.0.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v2.8.0
- [x] **Step 1:** تفعيل Subdomain (`reyzo-app.workers.dev`) وإنشاء قاعدة البيانات `reyzo-db` على Cloudflare D1.
- [x] **Step 2:** إنشاء الخادم الموحد `reyzo-api/` (`wrangler.toml`, `schema.sql`, `src/index.js`) بدون KV (PBKDF2 + HS256 JWT + Google ID Token + Brevo OTP + Presence في ذاكرة DO + الغرف والصوت WebSocket).
- [x] **Step 3:** تطبيق `schema.sql` على D1 (`5 tables` في `WEUR`)، نشر `reyzo-api` على `https://reyzo-api.reyzo-app.workers.dev`، وضبط الأسرار (`JWT_SECRET`, `GOOGLE_WEB_CLIENT_ID`, `BREVO_API_KEY`, `EMAIL_FROM`).
- [x] **Step 4:** تحديث تطبيق الأندرويد ليربط المصادقة والبروفايل والأصدقاء والغرف والصور واستعادة كلمة السر بـ `https://reyzo-api.reyzo-app.workers.dev` (مع حفظ وإرسال JWT Bearer Token) والإبقاء على `prime-ott-panel` للكتالوج فقط + إضافة `GOOGLE_WEB_CLIENT_ID` في `secrets.properties` المحلي (المتجاهل في Git).
- [x] **Step 5:** فحص حي ناجح لكل مسارات `reyzo-api`، رفع الإصدار إلى `v2.8.0` (`versionCode = 18`)، بناء الـ APK مع `GOOGLE_WEB_CLIENT_ID` الحقيقي، ورفعه على GitHub Releases (`v2.8.0`).

### Next Step (Optional Follow-ups)
- التأكد في Google Cloud Console أن بصمة SHA-1 لبناء هذا الـ APK (`F3:6B:C3:FB:30:7D:2F:BC:A5:B6:FB:E4:FF:D9:9A:0F:F2:2E:72:3F`) مسجّلة في Android OAuth Client (مع `com.primeott.app`) حتى تعمل نافذة Google Sign-In الحديثة فوراً على هذا الـ APK.
- التأكد في حساب Brevo أن بريد المرسل `reyzonsupport@gmail.com` موثّق (Verified Sender) لإرسال رموز استعادة كلمة السر.
- تدوير مفاتيح API (`CLOUDFLARE_API_TOKEN` و`BREVO_API_KEY`) كإجراء أمني إضافي بعد إكمال الإعداد.

---

## REYZO Admin Panel (v2.9.0) — Phase 1 COMPLETED ✅
- **Owner (`SUPER_ADMIN`):** `reyzonsupport@gmail.com` (auto-promoted on verified Google Sign-In or OTP-verified Owner Activation)
- **Backend API:** `https://reyzo-api.reyzo-app.workers.dev/api/admin/*` (deployed `v2.9.0-phase1`)
- **Frontend Pages (Cloudflare Pages):** `https://reyzo-admin.pages.dev`
- [x] **Phase 1.1 (D1 Migration):** إنشاء وتنفيذ `reyzo-api/migrations/002_admin_panel.sql` على `reyzo-db` (`12 tables`: أعمدة `role`, `is_banned`, `ban_reason`, `banned_at`, `last_login_at` + جداول `app_config`, `live_categories`, `live_channels`, `vod_overrides`, `notifications`, `notification_reads`, `audit_logs`).
- [x] **Phase 1.2 (Admin API + RBAC + Ban + Remote Config):** إنشاء `reyzo-api/src/admin.js` ودمجه في `reyzo-api/src/index.js` + نشره على `reyzo-api.reyzo-app.workers.dev` (حماية RBAC كاملة، تفعيل آمن للمالك بـ OTP عبر Brevo، إحصائيات DO الحية، إدارة المستخدمين والحظر، إعدادات `/api/app/config`، وسجل العمليات `audit_logs`).
- [x] **Phase 1.3 (`reyzo-admin` Frontend on Cloudflare Pages):** بناء ونشر لوحة التحكم الداكنة المتجاوبة بـ 3 لغات (AR RTL / EN / FR) على `https://reyzo-admin.pages.dev` (تسجيل الدخول، تفعيل المالك برمز OTP، لوحة الإحصائيات الحية، إدارة المستخدمين، الإعدادات عن بُعد، وسجل العمليات).
- [x] **Phase 1.4 (Android Integration):** ربط `OttRepository`, `SessionManager`, `FriendsManager`, `LoginActivity`, `MainActivity` بـ `/api/app/config` على `reyzo-api` مع شاشة وضع الصيانة (يتجاوزها المشرفون تلقائياً)، التحديث الإجباري (`min_version_code` + `update_url`)، معالجة الحظر الحي (`403 banned`)، و`feature_flags` + نجاح فحص `./gradlew compileReleaseKotlin`.
- **Live Verification Passed:** `/health`, `/api/app/config`, حظر تسجيل بريد المالك بدون تفعيل (`OWNER_USE_ACTIVATION`)، حظر `/api/admin/*` بدون توكن (`401`) وللمستخدم العادي (`403`)، دورة كاملة (`Ban -> 403 Login -> Unban -> Delete -> Audit Logs`) ثم تنظيف السجلات التجريبية من D1.

## REYZO Admin Panel (v2.9.0) — Phase 2 COMPLETED ✅
- [x] **Phase 2.1 (Content Backend — `reyzo-api/src/content.js`):**
  - مسارات التطبيق العامة: `/api/v2/catalog` (يقرأ من D1 مع fallback تلقائي لـ `prime-ott-panel` إن كان D1 فارغاً)، `/api/v2/vod-overrides`، و`/api/v2/vod-stream` (حجب الأفلام المخفية وحقن السيرفرات المخصصة بأولوية قصوى).
  - مسارات الإدارة (RBAC + Audit Log): CRUD كامل للأقسام (`/api/admin/categories`)، القنوات مع تعدد المصادر ووسم `is_hidden`/`is_broken` (`/api/admin/channels`)، زر استيراد بنقرة واحدة من `prime-ott-panel` (`/api/admin/catalog/import-panel`)، وتحكم VOD (`/api/admin/vod-overrides`).
- [x] **Phase 2.2 (Content Manager UI — `reyzo-admin/content-ui.js`):** 3 تبويبات كاملة باللغات الثلاث (أقسام البث، القنوات المباشرة مع محرر مصادر ديناميكي، وتحكم الأفلام والمسلسلات) + زر الاستيراد الفوري.
- [x] **Phase 2.3 (Android Integration):** ربط `OttRepository.kt` بـ `/api/v2/catalog` و`/api/v2/vod-overrides` (إخفاء الأفلام/المسلسلات تلقائياً في كل الواجهات والبحث)، وربط `PrimeVodExtractor.kt` بـ `/api/v2/vod-stream` لتطبيق السيرفرات المخصصة والحجب.

## REYZO Admin Panel (v2.9.0) — Phase 3 COMPLETED ✅
- [x] **Phase 3.1 (Operations Backend — `reyzo-api/src/operations.js`):**
  - مسارات مراقبة الغرف وإغلاقها إجبارياً (`/api/admin/rooms`, `POST /api/admin/rooms/:code/close` مع بث `ROOM_CLOSED` فوري عبر WebSocket في Durable Object وحذف الغرفة + تسجيل `ROOM_FORCE_CLOSED`).
  - نظام الإشعارات الكامل (`/api/admin/notifications` CRUD + عدّاد القراءات + `/api/notifications/inbox` و`/api/notifications/read` للأندرويد).
- [x] **Phase 3.2 (Operations UI — `reyzo-admin/ops-ui.js`):** شاشة الغرف النشطة بتحديث تلقائي + نافذة الإغلاق الإجباري مع سبب، وشاشة الإشعارات (إرسال عام أو لمستخدم محدد، نوع التنبيه، رابط إجراء، مدة صلاحية، إيقاف/تفعيل، حذف، وعدّاد قراءات).
- [x] **Phase 3.3 (Android Integration):** إنشاء `InAppNotificationManager.kt` وربطه في `MainActivity.kt` (عرض الإعلانات العامة `ANNOUNCEMENT_TEXT` والإشعارات غير المقروءة ببطاقة زجاجية أنيقة وإرسال إيصال القراءة) + تمرير سبب الإغلاق الإداري في `WatchRoomSyncClient.kt` و`WatchRoomActivity.kt` + حماية شاملة لكل مداخل `WatchRoomActivity` بـ `WATCH_TOGETHER_ENABLED`.

## REYZO v2.9.0 — Phase 4 Verification & APK Release COMPLETED ✅
- **Current Version:** `v2.9.0` (`versionCode = 19`)
- **Admin Panel URL (Cloudflare Pages):** https://reyzo-admin.pages.dev
- **Unified API URL (Cloudflare Workers):** https://reyzo-api.reyzo-app.workers.dev (`version: 2.9.0`)
- **APK Size:** `9.7 MB` (`GOOGLE_WEB_CLIENT_ID` verified baked in)
- **APK SHA-256:** `8e0d392f3dc86d43dea2e97a2b5290237efa28d6a8ed4e026aacef9cb2fd8857`
- **Direct APK Link:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/raw/v2.9.0/REYZO-v2.9.0.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v2.9.0
- [x] **Full E2E API Verification:** اختبار حي لكل المسارات (`Categories`, `Channels`, `/api/v2/catalog`, `isBroken`, `VOD Hide & Custom Streams`, `/api/v2/vod-stream`, `Rooms Monitor & Force-Close`, `Notifications & Inbox & Read Receipt`, `Remote Config PUT`, `Audit Logs`) ثم تنظيف جميع بيانات الاختبار من D1.
- [x] **Full Browser Button-by-Button UI Audit:** اختبار حي بالمتصفح على `https://reyzo-admin.pages.dev` لكل الشاشات السبع، التبويبات الفرعية، النوافذ المنبثقة، تبديل اللغات (AR RTL / EN LTR / FR LTR)، وتسجيل الخروج — `0` أخطاء Console.
- [x] **Release Build & Publish:** رفع الإصدار إلى `v2.9.0` (`versionCode = 19`)، بناء `./gradlew assembleRelease` بنجاح، ورفع `REYZO-v2.9.0.apk` على `apk-releases` + GitHub Release `v2.9.0`.

---

## REYZO v2.9.1 — Real-Time Sync, Full i18n Alerts, Active Rooms & UI Polish COMPLETED ✅
- **Branch:** `cleanup/restructure`
- **Current Version:** `v2.9.1` (`versionCode = 20`)
- **Admin Panel URL (Cloudflare Pages):** https://reyzo-admin.pages.dev
- **Unified API URL (Cloudflare Workers):** https://reyzo-api.reyzo-app.workers.dev (`version: 2.9.1`)
- **APK Size:** `9.7 MB` (`GOOGLE_WEB_CLIENT_ID` & `SOCIAL_API_URL` verified baked in)
- **APK SHA-256:** `af51ab95da34350fb18017b74e490785f3a2489ec9629640c5698d1e18df1cde`
- **Direct APK Link:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/raw/v2.9.1/REYZO-v2.9.1.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v2.9.1
- [x] **Step 1 (Backend `reyzo-api` + D1 Migration `003_i18n_messages.sql` + Admin Panel `reyzo-admin`):**
  - إضافة دعم اللغات الثلاث (`ar` / `en` / `fr`) في `app_config` و`notifications.i18n_json` (ترحيل `003_i18n_messages.sql` منفّذ على `reyzo-db`).
  - توحيد نبضة `POST /friends/heartbeat` (تدعم المستخدمين والزوار) لتعيد `invites + notifications + liveConfig` مترجمة فوراً حسب لغة التطبيق بدون إعادة تشغيل.
  - إضافة `POST /friends/offline` لإنهاء حالة «متصل الآن» فوراً وتقليص نافذة Presence إلى `22s`.
  - إصلاح اختفاء الغرف النشطة في لوحة التحكم واللوبي: إزالة الحذف الفوري للغرفة عند انقطاع WebSocket مؤقتاً، رفع مهلة عدم النشاط إلى `180s`، وحفظ تحديث `content_type` (`VOD`/`LIVE`) في `/api/watch/sync`.
  - ترقية `reyzo-admin` (`https://reyzo-admin.pages.dev`): تحديث تلقائي حي كل `4s`، شارات `LIVE TV / MOVIE` في جدول الغرف النشطة، وحقول ترجمة EN/FR للإشعارات وإعدادات التطبيق.
- [x] **Step 2 (Android Kotlin — Watch Together):** إزالة اسم المستخدم/«أنت» فوق رسائلي الصادرة (`WatchRoomAdapters.kt`)، تفعيل المزامنة الحية لدخول/خروج المشاركين (`USER_JOINED`/`USER_LEFT` في `WatchRoomSyncClient.kt` و`WatchRoomActivity.kt`)، إصلاح ظهور الغرف المفتوحة وتحديث اللوبي كل `4s` مع شارات التصنيف (عامة/خاصة + فيلم/قناة مباشرة) في `WatchLobbyManager.kt` و`WatchRoomsFragment.kt`.
- [x] **Step 3 (Android Kotlin — Real-Time Presence, Config Pulse & Localized Dialogs):** نبضة موحدة كل `6s` في `MainActivity.kt` مع إغلاق فوري لشاشة الصيانة عند تعطيلها وإرسال `POST /friends/offline` عند الخروج أو تسجيل الخروج، تحديث حي لقائمة الأصدقاء كل `3s` (`FriendsBottomSheet.kt`)، وإعادة تصميم نوافذ الصيانة/التحديث/الحظر/الإشعارات بتصميم متوازن (`wt_bg_dialog_card.xml`) ومترجم بالكامل (`AR`/`EN`/`FR`) في `MainActivity.kt` و`InAppNotificationManager.kt` و`LoginActivity.kt`.
- [x] **Step 4 (Live Verification & APK v2.9.1 Release):** نجاح الاختبارات الحية لـ `reyzo-api` (AR/EN/FR + Guest/User Pulse + Instant Offline + Active Rooms & LIVE/VOD Switch)، وبناء ورفع `REYZO-v2.9.1.apk` (`versionCode = 20`) على `apk-releases` وGitHub Releases (`HTTP 200`).

---

## REYZO v2.9.2 — External Push Notifications, Settings Redesign, Room Privacy Fix & 100% App Localization COMPLETED ✅
- **Branch:** `cleanup/restructure`
- **Current Version:** `v2.9.2` (`versionCode = 21`)
- **Admin Panel URL (Cloudflare Pages):** https://reyzo-admin.pages.dev
- **Unified API URL (Cloudflare Workers):** https://reyzo-api.reyzo-app.workers.dev (`version: 2.9.2`)
- **APK Size:** `11 MB` (`GOOGLE_WEB_CLIENT_ID` & `SOCIAL_API_URL` verified baked in)
- **APK SHA-256:** `a26f0553fa155c58625bf8b510ae80ec6eb941d42644884bef56d73b3c6ca8a4`
- **Direct APK Link:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/raw/v2.9.2/REYZO-v2.9.2.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v2.9.2
- [x] **Step 1 (Backend `reyzo-api` Deployed Live):**
  - إضافة أوامر `SET_PRIVACY` (تغيير الغرفة بين عامة وخاصة مع كلمة مرور اختيارية وتحديث السجل فوراً) و`SET_CHAT_LOCK` في `/api/watch/manage`.
  - دعم `backgroundPoll: true` وإرجاع `friendRequests` في `/friends/heartbeat` لجلب إشعارات الخلفية بدون تغيير حالة المستخدم الأوفلاين إلى أونلاين.
  - ترجمة جميع رسائل مسارات الأصدقاء (`/friends/request`, `/friends/respond`, `/friends/invite`) إلى AR/EN/FR حسب `lang` + نجاح الاختبار الحي.
- [x] **Step 2 (Android System Notifications + WorkManager):** إضافة `POST_NOTIFICATIONS` + `work-runtime-ktx:2.9.1` وإنشاء `ReyzoNotificationCenter.kt` و`ReyzoBackgroundNotifWorker` (3 قنوات مترجمة: إشعارات الإدارة، دعوات الغرف، طلبات الصداقة) مع منع التكرار بين داخل وخارج التطبيق.
- [x] **Step 3 (Room Privacy Toggle + Bottom Nav Fix + Watch Together 100% i18n):** ربط تبديل الخصوصية وقفل الدردشة بالسيرفر مع حقل كلمة مرور اختياري في `WatchRoomDialogs.kt` و`WatchRoomActivity.kt`، ضمان عودة شريط التنقل السفلي دائماً عبر `ensureBottomNavState()` في `MainActivity.kt` و`WatchRoomsFragment.kt` و`WatchLobbyManager.kt`، وتوحيد عرض وارتفاع جميع النوافذ المنبثقة.
- [x] **Step 4 (Professional Settings UI Redesign + Notification Preferences + Full App i18n Audit):** إعادة تنسيق `fragment_profile_settings.xml` و`ProfileSettingsActivity.kt` إلى 5 تصنيفات احترافية + قسم مخصّص لتخصيص الإشعارات الخارجية (مع زر اختبار فوري ورابط إعدادات النظام) + إصدار ديناميكي (`BuildConfig.VERSION_NAME`) + أسهم متكيفة LTR/RTL + إزالة جميع النصوص العربية الثابتة من كافة الشاشات (`FriendsManager`, `Login`, `Register`, `Watch`, `Ads`, `LiveTV`, `Player`, `Library`).
- [x] **Step 5 (Build & Release `REYZO v2.9.2`, `versionCode = 21`):** بناء ناجح (`BUILD SUCCESSFUL`) ورفع `REYZO-v2.9.2.apk` على `apk-releases` وGitHub Releases (`HTTP 200`).

---

## REYZO v3.0.0 — 100% Standalone `reyzo-api`, In-App APK Updater, Telegram Channel, Private Rooms & Real External Notifications COMPLETED ✅
- **Branch:** `cleanup/restructure`
- **Current Version:** `v3.0.0` (`versionCode = 22`)
- **Admin Panel URL (Cloudflare Pages):** https://reyzo-admin.pages.dev
- **Unified Standalone API URL:** `https://reyzo-api.reyzo-app.workers.dev` (`version: 3.0.0`, **0% dependency on `prime-ott-panel`**)
- **Official Telegram Channel:** `https://t.me/reyzo_official`
- **APK Size:** `11 MB` (`GOOGLE_WEB_CLIENT_ID` & standalone `reyzo-api` URL verified baked in)
- **APK SHA-256:** `c068302d981e65b4bf58025fe47ea710a9693240c952c429ddc46735bf574d0c`
- **APK Signing SHA-1 (Debug Keystore):** `7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`
- **Direct APK Link (HTTP 200 — جاهز لـ `update_url`):** https://github.com/makhloufadel2002-dotcom/PrimeOTT/raw/v3.0.0/REYZO-v3.0.0.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v3.0.0
- [x] **Step 1 (Standalone `reyzo-api` v3.0.0 + D1 Migration `004` + Backup):**
  - حفظ نسخة احتياطية كاملة من كتالوج وإعدادات `prime-ott-panel` في `reyzo-api/backups/prime-ott-panel-backup.json` والتحقق أن جميع الأقسام والقنوات موجودة بالكامل في `reyzo-db`.
  - تنفيذ ترحيل `reyzo-api/migrations/004_telegram_and_standalone_config.sql` على `reyzo-db` (`telegram_channel_url = https://t.me/reyzo_official`, `support_url`, وإعدادات Xtream في D1).
  - إزالة جميع الروابط والـ Fallbacks الخاصة بـ `prime-ott-panel` نهائياً من `reyzo-api/src/` وإضافة مسارات `/api/v2/subtitles` و`/api/app/activate` و`/api/admin/catalog/import-json` محلياً.
  - إخفاء الغرف الخاصة بالكامل من القائمة العامة `GET /api/watch/rooms`، وتثبيت تبديل الخصوصية (`SET_PRIVACY` + `playback_update.is_private`) بحيث تختفي الغرفة الخاصة وتعود فوراً عند إرجاعها عامة، ونشر `reyzo-api` v3.0.0 مع نجاح كل اختبارات E2E الحية.
- [x] **Step 2 (`reyzo-admin` Deployed Live):** إضافة حقلي `telegram_channel_url` و`support_url` في إعدادات التطبيق، واستبدال زر `prime-ott-panel` القديم باستيراد كتالوج JSON (`/api/admin/catalog/import-json`) مع ترجمة AR/EN/FR وفحص syntax ناجح، ونشره على Cloudflare Pages (`https://reyzo-admin.pages.dev` — `befa1497.reyzo-admin.pages.dev`) والتحقق الحي من كل العناصر الجديدة وغياب `prime-ott-panel` بالكامل.
- [x] **Step 3 (Android — In-App APK Updater):** إضافة `REQUEST_INSTALL_PACKAGES`، وتهيئة `FileProvider` + `res/xml/file_paths.xml`، وإنشاء `InAppUpdater.kt` بشريط تقدم حي وحل تلقائي لروابط GitHub Releases وطلب إذن التثبيت على أندرويد 8+، وربطه في نافذة التحديث الإجباري في `MainActivity.kt` وخيار التحقق اليدوي في الإعدادات.
- [x] **Step 4 (Android — Real External Notifications, Private Rooms, Telegram & 100% `reyzo-api` URLs):**
  - تتبع حقيقي لدخول وخروج التطبيق بالكامل في `PrimeOttApp.kt` (`ActivityLifecycleCallbacks`) لمنع تسجيل الخروج الوهمي عند التنقل بين الشاشات، وترقية `ReyzoNotificationCenter.kt` بتسلسل فحص خلفي متدرج (`12s -> 20s -> 35s -> 60s -> 90s -> 120s` + دوري كل 15 دقيقة) مع ترويسة JWT وقناة أصدقاء عالية الأهمية وإشعارات الإعلان العام.
  - إخفاء فلتر الغرف الخاصة من لوبي المشاهدة الجماعية (`activity_watch_room.xml` و`WatchLobbyManager.kt`) ومزامنة `is_private` في `WatchRoomSyncClient.kt` و`WatchRoomActivity.kt` و`WatchRoomDialogs.kt`.
  - إضافة زر قناة تيليغرام الرسمية (`https://t.me/reyzo_official`) ورابط الدعم الديناميكي من `SessionManager` في الإعدادات (`fragment_profile_settings.xml` و`ProfileSettingsActivity.kt`) مع ترجمة AR/EN/FR كاملة.
  - حذف جميع روابط `prime-ott-panel` و`prime-ott-friends` نهائياً من `app/build.gradle.kts`, `AndroidManifest.xml`, `OttRepository.kt`, `PrimeVodExtractor.kt`, `WatchRoomSubtitleManager.kt`, `SessionManager.kt`, و`secrets.properties.example`.
- [x] **Step 5 (Build & Release `REYZO v3.0.0`, `versionCode = 22`):** رفع `versionCode = 22` و`versionName = "3.0.0"`، بناء `./gradlew assembleRelease` بنجاح (`BUILD SUCCESSFUL`)، ورفع `REYZO-v3.0.0.apk` على فرع `apk-releases` + GitHub Release `v3.0.0` كملف مباشر قابل للتنزيل داخل التطبيق عبر `update_url`.

---

## REYZO v3.1.0 — Speaking Avatar Halo, True Edge-to-Edge Fullscreen, Android TV & Tablet Responsive UI, Smart Caching & Player Auto-Reconnect COMPLETED ✅
- **Branch:** `cleanup/restructure`
- **Current Version:** `v3.1.0` (`versionCode = 23`)
- **Admin Panel URL (Cloudflare Pages):** https://reyzo-admin.pages.dev
- **Unified Standalone API URL:** `https://reyzo-api.reyzo-app.workers.dev` (`version: 3.0.0`)
- **APK Size:** `10.1 MB` (`10,550,350` bytes — `GOOGLE_WEB_CLIENT_ID` & standalone `reyzo-api` URL verified baked in)
- **APK SHA-256:** `c83cc712fd866ea6e7b55faa81e712692ddb77402ef5c853c9a8d9725bfe0961`
- **APK Signing SHA-1 (Debug Keystore):** `7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`
- **Direct APK Link (HTTP 200 — جاهز لـ `update_url`):** https://github.com/makhloufadel2002-dotcom/PrimeOTT/raw/v3.1.0/REYZO-v3.1.0.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v3.1.0
- [x] **Feature 1 (Speaking Indicator on Profile Photo in Watch Together):**
  - ترقية `renderParticipantsCircles()` في `WatchRoomActivity.kt` و`ParticipantsAdapter` في `WatchRoomAdapters.kt` و`activity_watch_room.xml` (`clipChildren="false"`): عند تحدث مستخدم يضع صورة شخصية تظهر هالة زمردية نابضة (`ObjectAnimator` scale + alpha) حول الصورة، إطار زمردي واضح يحيط بالصورة والحرف الأول معاً، شارة ميكروفون حية عائمة فوق زاوية الصورة، وتلوين الاسم بالزمردي العريض أثناء الكلام.
- [x] **Feature 2 (True 100% Edge-to-Edge Fullscreen on Landscape Rotation in Watch Together):**
  - ترقية `applyFullscreenMode()` في `WatchRoomPlayerUI.kt` لتبديل `watchPlayerView.resizeMode` إلى `RESIZE_MODE_ZOOM` في الوضع الأفقي (وإعادته لـ `RESIZE_MODE_FIT` في الوضع العمودي)، خلفية `#000000`، تصفير كل الهوامش والحواف، تفعيل `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`، وملء الشاشة 100% للأفلام والمسلسلات وقنوات البث المباشر.
  - إضافة اكتشاف الوضع الأفقي الأولي عند دخول الغرفة وتوجيه `onConfigurationChanged` من `MainActivity.kt` مع حراسة ذكية للهواتف حتى تبقى الأجهزة اللوحية والتلفاز مريحة في الوضع الأفقي.
- [x] **Feature 3 (Android TV / Google TV / Fire TV + Full D-Pad Remote + Responsive Tablets `sw600dp`+):**
  - إضافة `DeviceDisplayUtils.kt` (كشف TV/Tablet/Landscape، حساب أعمدة الشبكة تلقائياً `3/4/5/6` للأفلام و`2/3/4` للمباريات، ارتفاع مشغّل تكيفي، توسيط الواجهات على الشاشات الكبيرة، وتأثير تركيز D-Pad بتوهّج قرمزي وتكبير لطيف `attachTvFocusEffect`).
  - إضافة `drawable/tv_banner_reyzo.xml` وأبعاد `values/dimens.xml` و`values-sw600dp/dimens.xml` و`values-sw720dp/dimens.xml`، وتحديث `AndroidManifest.xml` بدعم `android.software.leanback` (`required="false"`) و`LEANBACK_LAUNCHER` و`touchscreen`/`microphone` اختيارية.
  - تطبيق الشبكات المرنة وتأثير D-Pad والتحكم بأزرار الريموت (`Play/Pause`, `Seek ±10s/±15s`, `Menu/Overlay`) في `MainActivity.kt`, `AppSectionsFragments.kt`, `LiveTvFragment.kt`, `LiveTvAdapters.kt`, `PlayerActivity.kt`, `ContentDetailActivity.kt`, `WatchRoomActivity.kt`, `WatchRoomAdapters.kt`, `WatchRoomDialogs.kt`, `LoginActivity.kt`, `RegisterActivity.kt`, `ProfileSettingsActivity.kt` دون المساس بتجربة الهواتف.
- [x] **Feature 4 (Smart Caching — Local Persistence + Stale-While-Revalidate + Offline Fallback):**
  - إنشاء `SmartCacheManager.kt` لتخزين `/api/v2/catalog` (صلاحية طازجة 3 ساعات + تحديث بالخلفية حتى 24 ساعة)، `/api/app/config` (ساعة واحدة لكل لغة)، و`/api/v2/vod-overrides` (3 ساعات) مع Fallback كامل عند انقطاع الشبكة.
  - ربط التهيئة الفورية عند تشغيل التطبيق في `PrimeOttApp.kt` (`hydrateFromSmartCache`) ومنطق الاختصار والتحديث بالخلفية في `OttRepository.kt`، مع مسح الكاش الذكي من الإعدادات وإجبار التحديث عند «التحقق من التحديثات» أو «إعادة المحاولة في الصيانة».
- [x] **Feature 5 (Player Auto-Reconnect — 3 Progressive Retries + Focusable Retry Overlay):**
  - إنشاء `PlayerReconnectOverlay.kt` (بطاقة زجاجية داكنة مع عدّاد المحاولات التلقائية وزر «إعادة المحاولة» قابل للتركيز بالريموت) وترجمة كافة النصوص في `values`, `values-ar`, `values-en`, `values-fr`.
  - ترقية `PrimePlayerEngine.kt` و`LiveTvPlayerEngine.kt` بـ 3 محاولات إعادة اتصال تلقائية متدرجة (`1.8s -> 3.5s -> 6.0s`) مع `onReconnectStateChanged` و`retryCurrentSource()`، وربطها بالكامل في `PlayerActivity.kt`, `LiveTvFragment.kt`, `WatchRoomActivity.kt`, `ContentDetailActivity.kt`.
- [x] **Release Build & Publish (`REYZO v3.1.0`, `versionCode = 23`):** رفع `versionCode = 23` و`versionName = "3.1.0"`، بناء `./gradlew assembleRelease` بنجاح (`BUILD SUCCESSFUL`)، التحقق من `aapt2 dump badging` وتوقيع الـ APK، ورفع `REYZO-v3.1.0.apk` على `apk-releases` + GitHub Release `v3.1.0`.

---

## REYZO v3.1.1 — Force-Update Loop Fix, Brand-New REYZO Logo Everywhere & Luxury Incoming Watch Room Chat Bubbles COMPLETED ✅
- **Branch:** `cleanup/restructure`
- **Current Version:** `v3.1.1` (`versionCode = 24`)
- **Admin Panel URL (Cloudflare Pages):** https://reyzo-admin.pages.dev
- **Unified Standalone API URL:** `https://reyzo-api.reyzo-app.workers.dev`
- **APK Size:** `10.3 MB` (`10,763,682` bytes — `GOOGLE_WEB_CLIENT_ID` & standalone `reyzo-api` URL verified baked in)
- **APK SHA-256:** `1909e55c7f8cf037d34654c2628aac31a065e5e85434704d382aa9566b0afa37`
- **APK Signing SHA-1 (Debug Keystore):** `7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`
- **Direct APK Link (HTTP 200 — جاهز لـ `update_url`):** https://github.com/makhloufadel2002-dotcom/PrimeOTT/raw/v3.1.1/REYZO-v3.1.1.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v3.1.1
- [x] **Fix 1 (Force-Update Infinite Loop & Auto-Resume Installer):**
  - إضافة أعلام حالة صريحة (`isUpdateDialogShowing`, `isDownloadingUpdate`, `isAwaitingInstallPermission`, `isUpdateFlowActive()`) في `InAppUpdater.kt` و`MainActivity.kt` لمنع تكرار أو تكديس نافذة التحديث أثناء التحميل أو في `onResume()` أو عند كل نبضة `6s`.
  - الاحتفاظ بملف الـ APK المُحمَّل وإعادة استخدامه تلقائياً، واستئناف التثبيت فور العودة من إعدادات `REQUEST_INSTALL_PACKAGES` (`resumePendingInstallIfAllowed`) دون إعادة التحميل أو فتح نافذة مكررة (مع دعم `ProfileSettingsActivity.onResume()` أيضاً).
  - توحيد مقارنة الإصدارات في `SessionManager.kt` (`compareSemVer`, `needsForceUpdate`, `hasAvailableUpdate`) وتنظيف كاش إعدادات `/api/app/config` تلقائياً في `SmartCacheManager.init()` فور ترقية `BuildConfig.VERSION_CODE` لمنع بقاء أي علم تحديث قديم.
- [x] **Feature 2 (Brand-New Official REYZO Logo Everywhere):**
  - استبدال جميع أيقونات التطبيق (`mipmap-mdpi` حتى `mipmap-xxxhdpi` لـ `ic_launcher.png` و`ic_launcher_round.png`)، إضافة أيقونات أندرويد 8+ التكيفية (`mipmap-anydpi-v26/ic_launcher.xml`, `ic_launcher_round.xml`, `ic_launcher_foreground_reyzo.png`, `ic_launcher_background_reyzo.xml`)، وتحديث `drawable-nodpi/reyzo_app_logo.png`، بانر التلفاز `tv_banner_reyzo.xml`، شاشة البداية `activity_splash.xml`، تسجيل الدخول `activity_login_royal.xml`، الهيدر `fragment_home.xml`، والأيقونة الكبيرة للإشعارات الخارجية في `ReyzoNotificationCenter.kt`.
- [x] **Feature 3 (Luxury Incoming Chat Bubbles in Watch Together Room):**
  - ترقية `ChatAdapter` في `WatchRoomAdapters.kt` و`wt_bg_chat_bubble_other.xml` و`wt_bg_chat_bubble_me.xml`: استبدال الفقاعة الداكنة البسيطة بـ 5 تدرجات سينمائية فخمة متناسقة ومستقرة لكل مشارك (Sapphire / Amethyst / Emerald / Ocean Cyan / Velvet Rose) مع حدود مضيئة، حلقة لونية حول الصورة الشخصية، ذيل فقاعة متكيف مع RTL/LTR، وتصميم ملكي ذهبي مع شارة `HOST` خاصة بصاحب الغرفة.
- [x] **Release Build & Publish (`REYZO v3.1.1`, `versionCode = 24`):** رفع `versionCode = 24` و`versionName = "3.1.1"`، بناء `./gradlew assembleRelease` بنجاح، التحقق من التوقيع والـ Manifest، ورفع `REYZO-v3.1.1.apk` على `apk-releases` + GitHub Release `v3.1.1`.

---

## REYZO v3.1.2 — Unified Host Chat Bubble, Instant Participant Leave & Dedupe, Responsive Auth & Clickable Support Links COMPLETED ✅
- **Branch:** `cleanup/restructure`
- **Current Version:** `v3.1.2` (`versionCode = 25`)
- **Admin Panel URL (Cloudflare Pages):** https://reyzo-admin.pages.dev
- **Unified Standalone API URL:** `https://reyzo-api.reyzo-app.workers.dev`
- **APK Size:** `10.3 MB` (`10,773,206` bytes — `GOOGLE_WEB_CLIENT_ID` & standalone `reyzo-api` URL verified baked in)
- **APK SHA-256:** `4e7cb5f4989de3af41ca7699f54f4e8ca0cd00d1450f4788017ce0347b89d867`
- **APK Signing SHA-1 (Debug Keystore):** `7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`
- **Direct APK Link (HTTP 200 — جاهز لـ `update_url`):** https://github.com/makhloufadel2002-dotcom/PrimeOTT/raw/v3.1.2/REYZO-v3.1.2.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v3.1.2
- [x] **Watch Room — Unified `HOST` Chat Bubble (`WatchRoomAdapters.kt`):**
  - توحيد تصميم رسائل صاحب الغرفة (`isHost == true`) بحيث تظهر بنفس التدرج الذهبي الفاخر واسم المرسل وشارة `HOST / Hôte` عند صاحب الغرفة نفسه وعند باقي المشاركين (مع بقاء محاذاة الرسالة في جهة «رسائلي» عند المرسل وتكيّف ذيل الفقاعة مع RTL/LTR).
- [x] **Watch Room — Instant Leave Removal & No Duplicate Leave Notices (`WatchRoomActivity.kt` & `WatchRoomSyncClient.kt`):**
  - إضافة `recentlyLeftPeers` و`lastLeftNoticeAt` (debounce 20s) مع إزالة العضو المغادر لحظياً من `participantsMap` وتحديث الدوائر والعداد فوراً، وتصفية أي نسخة قديمة من `applyServerSyncResult` حتى لا يعود العضو المغادر للظهور أبداً، وإيقاف سباق `onImmediateSyncRequested` عند `USER_LEFT`، وإرسال `LEAVE` تلقائياً عند خروج غير المضيف في `release()`.
- [x] **Auth — Responsive Login & Register + Clickable Support Links (`AuthUiHelper.kt`, `activity_login_royal.xml`, `activity_register_royal.xml`, `LoginActivity.kt`, `RegisterActivity.kt`):**
  - توحيد عرض البطاقتين (`Connexion` و`Créer un compte`) عبر `AuthUiHelper.applyResponsiveAuthLayout()` لجميع المقاسات (هاتف صغير/كبير، تابلت، وAndroid TV — بحد أقصى موحد `480dp` وتعديل تلقائي عند تدوير الشاشة `onConfigurationChanged`).
  - جعل `Se souvenir de moi` في سطر واحد بدون نزول كلمة `moi`، وفصل حقلي `Nom complet` و`Nom d'utilisateur` في سطرين كاملَي العرض في شاشة إنشاء الحساب.
  - إضافة نافذة الدعم التفاعلية (`AuthUiHelper.showSupportBottomSheet`) في كلتا الشاشتين مع روابط قابلة للنقر (`ClickableSpan` + بطاقات مباشرة) لتيليغرام (`@REYZO_Support` / `SessionManager.SUPPORT_URL`) والبريد الإلكتروني (`mailto:reyzonsupport@gmail.com`).
- [x] **Release Build & Publish (`REYZO v3.1.2`, `versionCode = 25`):** رفع `versionCode = 25` و`versionName = "3.1.2"`، بناء `./gradlew assembleRelease` بنجاح، ورفع `REYZO-v3.1.2.apk` على `apk-releases` + GitHub Release `v3.1.2`.

---

## REYZO v3.2.0 — New Official Ribbon Logo, Instant Live Friends Search, Localized Security Reset Emails & Redesigned Support/About Sheets COMPLETED ✅
- **Branch:** `cleanup/restructure`
- **Current Version:** `v3.2.0` (`versionCode = 26`)
- **Admin Panel URL (Cloudflare Pages):** https://reyzo-admin.pages.dev
- **Unified Standalone API URL:** `https://reyzo-api.reyzo-app.workers.dev` (`version: 3.2.0`, deployed live)
- **APK Size:** `10.0 MB` (`10,510,146` bytes — `GOOGLE_WEB_CLIENT_ID` & standalone `reyzo-api` URL verified baked in)
- **APK SHA-256:** `c3a437b89fe4bc2a24c15e0bc96344908a8ce71bc310be42a5360e37b7674238`
- **APK Signing SHA-1 (Debug Keystore):** `7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`
- **Direct APK Link (HTTP 200 — جاهز لـ `update_url`):** https://github.com/makhloufadel2002-dotcom/PrimeOTT/raw/v3.2.0/REYZO-v3.2.0.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v3.2.0
- [x] **New Official REYZO Logo Everywhere:**
  - استبدال جميع أيقونات التطبيق (`mipmap-mdpi..xxxhdpi` لـ `ic_launcher.png` و`ic_launcher_round.png`، أيقونات أندرويد 8+ التكيفية بخلفية `#000000`، `reyzo_app_logo.png` في شاشة البداية وتسجيل الدخول والهيدر وبانر التلفاز والإشعارات الخارجية) + استضافته على `GET /assets/reyzo-logo.png` في `reyzo-api` لقالب الإيميل (`reyzo-api/src/logo.js`).
- [x] **Redesigned Support Sheets (`AuthUiHelper.kt` & `ProfileSettingsActivity.kt`):**
  - نافذة الدعم في تسجيل الدخول وإنشاء الحساب: حذف السطور النصية المكررة، عنوان مترجم (`Besoin d'aide ?` / `Need help?` / `هل تحتاج مساعدة؟`) مع سطر فرعي (`Notre équipe vous répond sous 24 h`)، بطاقتان بأيقونات واضحة (Telegram + Email)، واستبدال زر الإغلاق الأحمر السفلي بأيقونة إغلاق علوية `✕`.
  - نافذة `Support & About` في الإعدادات (`ProfileSettingsActivity.kt`): نفس التصميم الموحد بأيقونة إغلاق علوية `✕` و4 بطاقات منظمة بأيقونات وسطر فرعي منفصل بدون التفاف نص (`Official Telegram Channel @reyzo_official`، `Support on Telegram @REYZO_Support`، `Email Support reyzonsupport@gmail.com`، `Check for Updates` باللون الزمردي) مع أسهم `↗`/`›` وتركيز D-Pad لـ Android TV.
- [x] **Password Reset Security Email (`reyzo-api/src/index.js` — Deployed Live):**
  - شعار REYZO الرسمي في أعلى الإيميل، اسم مرسل قصير `REYZO`، إزالة ترويسات `List-Unsubscribe` / `List-Unsubscribe-Post` (إيميل أمني)، إرسال الإيميل بنفس لغة التطبيق (`ar` / `fr` / `en`)، وتذييل بروابط الدعم (`@REYZO_Support` + `reyzonsupport@gmail.com`).
- [x] **Instant Live Friends Search (`reyzo-api/src/index.js`, `FriendsManager.kt`, `FriendsBottomSheet.kt`):**
  - إضافة `GET /api/friends/search?q=...` في `reyzo-api` للبحث الفوري في D1 (`LIMIT 10`) مع استبعاد المستخدم الحالي وإرجاع `id`, `name`, `username`, `avatar_url`, `avatar_base64`, `status` (`none` / `pending` / `friend`).
  - تطوير حقل الإضافة في `FriendsBottomSheet.kt` إلى بحث حي بـ `debounce 300ms` يعرض النتائج فوراً بالصورة والاسم و`@username` وزر حالة ذكي (`Add` / `Pending` / `Friends`) مع الإبقاء على زر الإضافة المباشرة.
- [x] **Deploy & Release (`REYZO v3.2.0`, `versionCode = 26`):** نشر `reyzo-api` v3.2.0 على Cloudflare Workers والتحقق الحي من كل المسارات، وبناء ونشر `REYZO-v3.2.0.apk` على `apk-releases` + GitHub Release `v3.2.0`.

---

## REYZO v3.2.1 — Iconic Sculpted R Logo, Netflix-Grade Cinematic Intro, Global Keyboard/IME Fix, Clean Home Header & Support & About Polish COMPLETED ✅
- **Branch:** `cleanup/restructure`
- **Current Version:** `v3.2.1` (`versionCode = 27`)
- **Admin Panel URL (Cloudflare Pages):** https://reyzo-admin.pages.dev
- **Unified Standalone API URL:** `https://reyzo-api.reyzo-app.workers.dev` (`version: 3.2.0`, updated `/assets/reyzo-logo.png` deployed live)
- **APK Size:** `10.0 MB` (`10,448,390` bytes — `GOOGLE_WEB_CLIENT_ID` & standalone `reyzo-api` URL verified baked in)
- **APK SHA-256:** `a47fbb2849605b6f5aa5f1348a3089538e575592b5d9c7c66a5c1a0459e1189c`
- **APK Signing SHA-1 (Debug Keystore):** `7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`
- **Direct APK Link (HTTP 200 — جاهز لـ `update_url`):** https://github.com/makhloufadel2002-dotcom/PrimeOTT/raw/v3.2.1/REYZO-v3.2.1.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v3.2.1
- [x] **New Iconic Sculpted Crimson `R` Logo Everywhere:**
  - استبدال الشعار الجديد في جميع الدقات (`mipmap-mdpi..xxxhdpi`، أيقونات أندرويد 8+ التكيفية `#000000`، `reyzo_app_logo.png` لشاشة البداية وتسجيل الدخول وبانر التلفاز والإشعارات) ونشره على `GET /assets/reyzo-logo.png` في `reyzo-api` لقالب الإيميل (`14.9 KB`, `HTTP 200`).
- [x] **Netflix-Grade Cinematic Launch Intro (`SplashActivity.kt` & `activity_splash.xml` & `AndroidManifest.xml`):**
  - تحويل `SplashActivity` إلى نقطة الدخول الرئيسية (`LAUNCHER` و`LEANBACK_LAUNCHER`) بدخلة سينمائية من 7 مراحل (إضاءة قرمزية متوهجة، دخول ثلاثي الأبعاد لشعار `R` مع حلقتَي نبض طاقة وبريق معدني مائل، ظهور حركي لـ `REYZO` بتضييق تباعد الأحرف، خط ليزر أحمر متمدد، وانتقال ناعم إلى `MainActivity` أو `LoginActivity` مع تهيئة الكاش بالخلفية).
- [x] **Home Header & Support & About Polish (`fragment_home.xml`, `ProfileSettingsActivity.kt`, `AuthUiHelper.kt`):**
  - حذف أيقونة الشعار الصغيرة على يسار `REYZO ▶ TV` في الهيدر الرئيسي وضبط التوازن والهوامش مع زر البحث عبر الهواتف والتابلت والتلفاز.
  - حذف زر الإغلاق `✕` من نافذة `Support & About` في الإعدادات مع إبقاء البطاقات الأربع كما هي تماماً.
- [x] **Global Keyboard / IME Overlap Fix (`KeyboardInsetsHelper.kt`, `AndroidManifest.xml`, `MainActivity.kt`, `WatchRoomActivity.kt`, `LoginActivity.kt`, `RegisterActivity.kt`, `ProfileSettingsActivity.kt`, `FriendsBottomSheet.kt`, `WatchRoomDialogs.kt`, `AppSectionsFragments.kt`):**
  - إنشاء `KeyboardInsetsHelper` لإدارة `WindowInsetsCompat.Type.ime()` بدون Double-Padding وتفعيل `windowSoftInputMode="adjustResize"` على جميع شاشات الإدخال (`MainActivity`, `WatchRoomActivity`, `LoginActivity`, `RegisterActivity`, `ProfileSettingsActivity`).
  - في `WatchRoomActivity`: تقليص المساحة العلوية مؤقتاً عند فتح الكيبورد عمودياً وإخفاء شريط التنقل السفلي في `MainActivity` مع تمرير آخر الرسائل ليبقى مربع الكتابة `Write a message...` وزر الإرسال ظاهرين 100% فوق الكيبورد، وتعميم الحل على جميع الـ `BottomSheetDialog` ونافذة البحث.
- [x] **Release Build & Publish (`REYZO v3.2.1`, `versionCode = 27`):** رفع `versionCode = 27` و`versionName = "3.2.1"`، بناء `./gradlew assembleRelease` بنجاح، التحقق من `aapt2 dump badging` وتوقيع الـ APK، ورفع `REYZO-v3.2.1.apk` على `apk-releases` + GitHub Release `v3.2.1`.

---

## REYZO v3.2.2 + Admin Panel v3.3 + `reyzo-api` v3.3.0 — Full 13-Point Admin Control Center & WatchRoom IME Root-Cause Fix COMPLETED ✅
- **Branch:** `cleanup/restructure`
- **Current App Version:** `v3.2.2` (`versionCode = 28`)
- **Admin Panel URL (Cloudflare Pages — Deployed Live):** https://reyzo-admin.pages.dev
- **Unified Standalone API URL (Deployed Live):** `https://reyzo-api.reyzo-app.workers.dev` (`version: 3.3.0`, Zero-KV D1 + Durable Objects)
- **APK Size:** `10.0 MB` (`10,455,350` bytes)
- **APK SHA-256:** `25602ea352ad3fa07333eddae13fcba7a556b13598767aed754e00c75c83cae2`
- **APK Signing SHA-1:** `7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`
- **Direct APK Link (HTTP 200 — جاهز لـ `update_url`):** https://github.com/makhloufadel2002-dotcom/PrimeOTT/raw/v3.2.2/REYZO-v3.2.2.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v3.2.2
- [x] **Admin Panel v3.3 & `reyzo-api` v3.3.0 (All 13 Features Live):**
  1. **Brand Identity & Mobile Card Tables:** شعار `R` القرمزي (`/assets/reyzo-logo.png`) في Favicon وشاشة الدخول والشريط الجانبي، وتحويل الجداول إلى بطاقات مرتبة تلقائياً على شاشات الهاتف (`< 720px`).
  2. **GitHub Releases Sync & APK Tester:** زر **جلب آخر إصدار من GitHub** (`/api/admin/tools/latest-github-release`) + زر **فحص الرابط (Test APK)** (`/api/admin/tools/test-url`) مع تحديث الافتراضي إلى `3.2.2`.
  3. **Dashboard Analytics & Quick Toggles:** رسم بياني لآخر 14 يوماً للمستخدمين الجدد، توزيع المصادقة والغرف، وأزرار تحكم سريعة مباشرة لوضع الصيانة والتحديث الإجباري.
  4. **Users Upgrades:** نافذة تفاصيل المستخدم (`GET /api/admin/users/:id` مع الصورة وعدد الأصدقاء وسجل العمليات)، زر إشعار مباشر، وتصدير **CSV / JSON** (`/api/admin/users/export`).
  5. **Content Manager & Stream Health Test:** فحص البث الحي (`Test Stream`) لكل قناة، فلترة سريعة، وتصدير الكتالوج JSON (`/api/admin/catalog/export`).
  6. **Live Watch Rooms Controls (Zero-KV عبر `RoomHubDO`):** عرض الحاضرين، إرسال رسالة نظام من الإدارة (`ADMIN_BROADCAST`)، كتم الصوت للجميع (`MUTE_ALL`)، وطرد مستخدم (`USER_KICKED`) بدون أي استهلاك KV.
  7. **Notification Templates & Live Phone Preview:** 4 قوالب جاهزة بضغطة زر ومعاينة حية على هاتف باللغات الثلاث (AR / EN / FR).
  8. **Cloudflare Daily Usage Monitor:** بطاقة مراقبة استهلاك Workers / D1 وتأكيد `0% KV` (Zero-KV) مع تنبيه واضح عند تجاوز `70%`.
  9. **Remote Config Fields:** حقول `@reyzo_official`، `@REYZO_Support`، بريد الدعم `support_email`، ومفتاح + نص شريط الإعلان العلوي الاختياري داخل التطبيق (`HomeFragment`).
  10. **Release History & Quick Rollback:** حفظ آخر 5 إصدارات تلقائياً مع زر رجوع سريع (`/api/admin/releases/rollback`).
  11. **Multilingual Update Changelog (AR / FR / EN):** 3 خانات لملاحظات التحديث تُعرض تلقائياً داخل نافذة التحديث في التطبيق (`MainActivity` و`InAppUpdater`) بلغة المستخدم.
  12. **Smart Import Auto-Cleaning (JSON & M3U):** حذف الفواصل الديكورية (`---`, `⭐⭐`, `◉◉`, `••`)، حذف شعارات `data:image/base64` والروابط الناقصة، ومنع التكرار تلقائياً مع تقرير تنظيف فوري.
  13. **Security & Audit Log:** إخفاء بيانات دخول Xtream (Write-only)، تنقية الأسرار من سجلات العمليات تلقائياً، وتوثيق كل الإجراءات الحساسة في `audit_logs`.
- [x] **WatchRoom Portrait Keyboard (IME) Root-Cause Fix (`KeyboardInsetsHelper.kt`, `WatchRoomActivity.kt`, `activity_watch_room.xml`):**
  - اعتماد رصد مزدوج للكيبورد (`WindowInsetsCompat.Type.ime()` + `OnGlobalLayoutListener` عبر `getWindowVisibleDisplayFrame`) على الحاوية الجذرية الظاهرة دائماً `rootWatchTogether` بدلاً من الحاوية المخفية عند البداية.
  - عند فتح الكيبورد في الوضع العمودي: إخفاء `participantsScrollRow` و`roomInfoRow` (وشريط الإيموجي إن كان مفتوحاً)، وتقليص ارتفاع مشغّل الفيديو ديناميكياً حسب الارتفاع المرئي الفعلي فوق الكيبورد لضمان `minHeight >= 176dp` للدردشة وبقاء `chatComposerBar` (حقل `Write a message...` + زر الإرسال) ظاهراً 100% فوق لوحة المفاتيح مع عودة سلسة عند إغلاق الكيبورد.

---

## REYZO v3.3.0 — Merged Ultra-Fast Player, FHD Auto-Upgrade, Pro Subtitle Engine, Live TV Redesign, Full Favorites & Offline Movie Downloader COMPLETED ✅
- **Branch:** `cleanup/restructure`
- **Current App Version:** `v3.3.0` (`versionCode = 29`)
- **Admin Panel URL (Cloudflare Pages):** https://reyzo-admin.pages.dev
- **Unified Standalone API URL:** `https://reyzo-api.reyzo-app.workers.dev` (`version: 3.3.0`, Zero-KV D1 + Durable Objects)
- **APK Size:** `10.1 MB` (`10,595,608` bytes, `isMinifyEnabled = false`)
- **APK SHA-256:** `aa265b11515fdd9dd7302e2e6be14be83a2455d443b784038bd5c7219fb1664e`
- **APK Signing SHA-1 (Official Signed Original Key — Verified):** `7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`
- **Direct APK Link (HTTP 200 — جاهز لـ `update_url`):** https://github.com/makhloufadel2002-dotcom/PrimeOTT/raw/v3.3.0/REYZO-v3.3.0.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v3.3.0
- **Zero-Loss Merge Guarantee:** تم دمج كل تطويرات `v3.2.2` (الشعار المنحوت الجديد، الدخلة السينمائية، `reyzo-api` المستقل، `SmartCacheManager`، `InAppUpdater`، `ReyzoNotificationCenter`، `KeyboardInsetsHelper`، `PlayerReconnectOverlay`، `DeviceDisplayUtils` لـ Android TV / D-Pad والتابلت، نوافذ الدعم، شريط الإعلان، وتحديثات لوحة التحكم) مع كامل ترقيات المشغل والترجمة والبث المباشر والمفضلة والتحميل بدون أي خسارة من الطرفين.
- [x] **1. Sub-Second Movie Startup & Smart FHD Auto-Upgrade (`PrimePlayerEngine.kt`, `PrimeVodExtractor.kt`, `ContentDetailActivity.kt`, `MovieInlinePlayerController.kt`):**
  - كاش محلي مشترك `SimpleCache` بحجم `120MB` (`media3-database`) + عميل `OkHttp` موسّع (`64/16`) + `DefaultLoadControl` بإقلاع في `250ms` + تقدير سرعة أولي `6.5 Mbps` لبدء الفيديو فوراً بجودة `1080p/720p` بدلاً من `SD` + الحفاظ على الشاشة عبر `PlayerView.keepScreenOn` (بدون `setWakeMode`) مع الإبقاء على إعادة الاتصال التلقائي المتدرجة (`3 محاولات` + `PlayerReconnectOverlay`).
  - تسخين مسبق `prefetchForVod` عند النقر من كل شاشات التطبيق + سباق `t=0ms` متوازٍ مع احترام `OttRepository.isVodHidden` و`AppConfig.REYZO_API_URL` (`reyzo-api`) + إصلاح خلل استحواذ السيرفرات المعطلة على روابط `vidlink.pro` + ترقية صامتة في الخلفية من `SD` إلى `FHD/HD` دون إشعار المستخدم بانقطاع (`seamlesslyUpgradeSource`).
  - إصلاح `headlessSnifferWebView` (`360x200dp INVISIBLE`) مع حظر `.ts/.m4s` وحقن `HTMLMediaElement.src` + دعم كامل لمفاتيح ريموت Android TV (`onKeyDown` + `attachTvFocusEffect`) وإيماءات اللمس (القفز التراكمي بالنقر المزدوج، السحب الأفقي للتقديم/التأخير، اختيار المسار الصوتي، وزر الحلقة التالية).
- [x] **2. Pro Multi-Source Subtitle Engine (`SubtitleEngine.kt`, `OttRepository.kt`, `dialog_subtitles_sheet.xml`, `WatchRoomSubtitleManager.kt`):**
  - جلب متوازٍ من `reyzo-api/api/v2/subtitles` + Wyzie + Stremio OpenSubtitles v3 + استخراج تلقائي لترجمات HLS المدمجة (`#EXT-X-MEDIA:TYPE=SUBTITLES`)، فك ضغط GZIP/ZIP، كشف تلقائي لترميز العربية (`UTF-8`/`UTF-16`/`Windows-1256`)، دعم SRT/VTT/ASS، بحث ثنائي `O(log N)` مع تنسيق RTL BiDi (`\u200F`)، ومعاينة حية للون/حجم/خلفية ومزامنة `±0.1s`.
- [x] **3. Complete Live TV Redesign & Fast Zapping (`LiveTvFragment.kt`, `LiveTvAdapters.kt`, `LiveTvPlayerEngine.kt`, `fragment_live_tv.xml`, `item_channel*.xml`, `item_category.xml`):**
  - واجهة Live TV احترافية مع مشغّل متكيف للهواتف والتابلت والتلفاز (`DeviceDisplayUtils.adaptivePlayerHeightPx`)، إقلاع سريع `400ms` و`5 Mbps` مع HLS Chunkless + DASH + `PlayerReconnectOverlay`، درج قنوات سريع في ملء الشاشة، قفل شاشة حقيقي، إيماءات السطوع والصوت، شريط "يُعرض الآن"، بحث شامل فوري، تبويبات (الكل / المفضلة / الأخيرة)، تبديل القائمة/الشبكة المرنة (`matchGridSpanCount`)، وتأثير تركيز D-Pad كامل لأجهزة Android TV.
- [x] **4. Persistent Favorites & Built-In Offline Movie Downloader (`MovieDownloadManager.kt`, `SessionManager.kt`, `AppSectionsFragments.kt`, `fragment_home.xml`, `ProfileSettingsActivity.kt`, `fragment_profile_settings.xml`, `ProfileFragment.kt`):**
  - إصلاح حفظ المفضلة بـ CSV + JSON كامل (`favorite_vod_items_v2_json`) مع صف «مفضلتي» الحي في الرئيسية، شريحة `♥ المفضلة` في الأفلام والمسلسلات، ونوافذ المفضلة والسجل التفاعلية في البروفايل (مع الإبقاء على هيدر الرئيسية النظيف وشريط الإعلان وتصميم الإعدادات ذي الـ 5 أقسام بالكامل).
  - محرّك تحميل داخلي حقيقي للأفلام والحلقات يدعم الروابط المباشرة وHLS `.m3u8` متعددة الجودات (4 عمال متوازين + `#EXT-X-MAP` + فك تشفير AES-128)، الحفظ في `Downloads/REYZO`، شريط تقدم وإشعار آمن، ومدير التحميلات في البروفايل مع التشغيل بدون إنترنت (`Play Offline`).
- [x] **5. 3-Language i18n (`AR / FR / EN`) & Build Verification:**
  - دمج `46` مفتاح ترجمة جديد مع `432` مفتاحاً موجوداً (`478` مفتاحاً مطابقاً في اللغات الثلاث بدون أي تضارب)، والتحقق من `assembleRelease` (`BUILD SUCCESSFUL`) و`apksigner verify` و`aapt2 dump badging`.

---

## REYZO v3.3.1 — Home Hero Banner Redesign, Dynamic Brand-Themed Streaming Platforms Hub, Anti-Freeze Dedicated Live TV Player & WOW Left-Categories Live TV UI COMPLETED ✅
- **Branch:** `cleanup/restructure`
- **Current App Version:** `v3.3.1` (`versionCode = 30`)
- **Admin Panel URL (Cloudflare Pages):** https://reyzo-admin.pages.dev
- **Unified Standalone API URL:** `https://reyzo-api.reyzo-app.workers.dev` (`version: 3.3.0`, Zero-KV D1 + Durable Objects)
- **APK Signing SHA-1 (Official Signed Original Key via GitHub Actions):** `7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`
- **Direct APK Link (Official Signed GitHub Release — جاهز لـ `update_url`):** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.3.1/REYZO-v3.3.1.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v3.3.1
- [x] **1. Home Hero Banner Redesign (`fragment_home.xml`, `item_hero_banner.xml`, `bg_hero_play_badge_red.xml`, `bg_btn_watch_now_crimson.xml`, `bg_btn_hero_fav_dark.xml`, `AppSectionsFragments.kt`):**
  - شارة تشغيل قرمزية في هيدر `REYZO ▶ TV`، كاروسيل Hero طويل بزوايا `20dp` وشارتي التقييم (أعلى اليسار) والسنة (أعلى اليمين) وعنوان عريض أبيض أسفل البطاقة بمحاذاة البداية، مع زر `▶ Watch Now` القرمزي وزر المفضلة الداكن المحدّد أسفل الكاروسيل.
- [x] **2. Dynamic Brand-Themed Streaming Platforms Hub (`StreamingPlatformHub.kt`, `OttRepository.kt`, `fragment_home.xml`, `AppSectionsFragments.kt`):**
  - صف دائري تفاعلي لـ 9 منصات عالمية أسفل أزرار الـ Hero مباشرة (**NETFLIX**، **HBO Max**، **Disney+**، **Prime Video**، **Apple TV+**، **Paramount+**، **Hulu**، **SHAHID**، **Crunchyroll**) مع شعارات Vector/Canvas فائقة الدقة ودعم D-Pad لـ Android TV.
  - عند الدخول لأي منصة تُفتح شاشة كاملة تتلوّن ديناميكياً بهوية ولون المنصة الحقيقي (أحمر Netflix، بنفسجي HBO، سماوي Disney+، أزرق Prime، أخضر Hulu/Shahid، برتقالي Crunchyroll...) مع بحث مخصّص داخل المنصة، تبويبي `Series` / `Movies` متساويين، وشبكة بوسترات متجاوبة (`3` أعمدة على الهاتف وأكثر على التابلت/التلفاز) تجلب أعمال المنصة حصرياً من TMDB (`with_networks` + `with_type=4|2` للمسلسلات، `with_watch_providers` + `flatrate` للأفلام مع استبعاد برامج الحوار والأخبار والتحقق عند البحث).
- [x] **3. Dedicated Anti-Freeze Live TV Player Engine (`LiveTvPlayerEngine.kt`):**
  - إعادة بناء جذرية لمحرك البث المباشر المستقل للقضاء على التجمّد والبلوكاج في بث `.ts` و`.m3u8`: عميل `OkHttp` مخصّص بـ `HTTP/1.1` + `ConnectionPool(0)` وترويسة `Connection: close` لإغلاق مقابس `.ts` فوراً عند تبديل القناة بدون تعليق.
  - إزالة `FLAG_ALLOW_NON_IDR_KEYFRAMES` وتفعيل `TsExtractor.MODE_SINGLE_PMT` و`setTsExtractorTimestampSearchBytes(600 * 188)` و`setAllowChunklessPreparation(false)` و`DefaultRenderersFactory.setEnableDecoderFallback(true)` و`C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF` مع تحكم سرعة لطيف (`0.99f..1.01f`).
  - ضبط Buffer متوازن لبث IPTV الحقيقي (`10s..36s`, `playback=1.4s`, `rebuffer=3.0s`) + عداد تسلسل `playSeq` لعزل تقليب القنوات السريع + إعادة إنشاء نظيفة لـ `ExoPlayer` عند أخطاء MediaCodec + **مراقب تجمّد تلقائي (`Freeze Watchdog`)** يكتشف توقف الإطارات الصامت بعد `8.5s` ويعيد الاتصال أو يبدّل للسيرفر الاحتياطي تلقائياً.
- [x] **4. WOW Live TV UI & Left Vertical Panel-Ordered Categories (`fragment_live_tv.xml`, `LiveTvFragment.kt`, `LiveTvAdapters.kt`, `item_category.xml`, `item_channel.xml`, `live_bg_*.xml`):**
  - خلفية سينمائية فاخرة بتوهج قرمزي/أزرق عميق (`createLiveTvLuxuryBackdrop` + `live_bg_page_ambient.xml`) وإطار زجاجي `16dp` أنيق لمشغّل `TextureView` (يتمدد بسلاسة لملء الشاشة الكامل عند التكبير) مع زر إعادة تحميل سريع `↻` في شريط «يُعرض الآن».
  - عمود باقات عمودي على اليسار (`leftCategoriesRail`, `layoutDirection="ltr"`) يعرض الأقسام واحداً فوق الآخر بنفس ترتيب لوحة التحكم بالضبط، حيث يتلوّن القسم المختار باللون **الأحمر** والباقي بتصميم زجاجي داكن نظيف، وتظهر قنوات القسم المختار مباشرة على اليمين مع دعم D-Pad كامل (`nextFocusLeft`/`nextFocusRight`).
- [x] **5. 3-Language i18n (`AR / FR / EN`) & Automated Official Signed Release (`483` keys):**
  - إضافة `5` مفاتيح ترجمة جديدة في اللغات الثلاث (`483` مفتاحاً مطابقاً)، التحقق من البناء المحلي (`BUILD SUCCESSFUL`, `versionCode = 30`, `versionName = 3.3.1`)، وإطلاق التوقيع الرسمي التلقائي عبر GitHub Actions (`v3.3.1`).

---

## REYZO v3.3.2 — Dedicated Native LibVLC IPTV Live Player, Pure OLED Black Live TV Split-Screen, Official TMDB Platform Logos, Full-Screen StreamingPlatformActivity & Smooth 3D Tilted Home Carousel COMPLETED ✅
- **Branch:** `cleanup/restructure`
- **Current App Version:** `v3.3.2` (`versionCode = 31`)
- **Admin Panel URL (Cloudflare Pages):** https://reyzo-admin.pages.dev
- **Unified Standalone API URL:** `https://reyzo-api.reyzo-app.workers.dev`
- **APK Signing SHA-1 (Official Signed Original Key via GitHub Actions):** `7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`
- **Direct APK Link (Official Signed GitHub Release — جاهز لـ `update_url`):** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.3.2/REYZO-v3.3.2.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v3.3.2
- [x] **1. Dedicated Native LibVLC IPTV Live TV Player (`LiveTvPlayerEngine.kt`, `app/build.gradle.kts`, `fragment_live_tv.xml`, `LiveTvFragment.kt`):**
  - استبدال محرّك البث المباشر بمحرك **`org.videolan.android:libvlc-all:3.6.5` (VLC + FFmpeg)** المستقل 100% خصيصاً لقنوات البث المباشر (`.ts` / `.m3u8` / `.mpd` / `4K HEVC` / `Interlaced H.264 50fps`) عبر **`VLCVideoLayout` (`SurfaceView`)** للقضاء التام على تجمّد الصورة بعد 3 ثوانٍ وتداخل الإطارات مع استمرار الصوت.
  - ضبط خيارات IPTV الاحترافية (`--network-caching=1500`, `--live-caching=1500`, `--http-reconnect`, `--clock-jitter=0`, `--clock-synchro=0`, `--deinterlace=-1`, `--deinterlace-mode=yadif`, `--drop-late-frames`, `--skip-frames`)، فك تشفير هجين (`HW+ Auto` مع تحويل تلقائي لـ `FFmpeg SW` عند أي خلل + زر تبديل يدوي داخل نافذة السيرفرات)، وإغلاق غير حاجز للمقابس القديمة بالخلفية عند تقليب القنوات.
  - حصر المكتبات الأصلية في `arm64-v8a` و`armeabi-v7a` مع تفعيل `jniLibs.useLegacyPackaging = true` لتقليص حجم الـ APK بأكثر من 50%.
- [x] **2. Pure OLED Black Live TV Split-Screen & Brand Logos (`fragment_live_tv.xml`, `LiveTvAdapters.kt`, `LiveBrandLogoResolver.kt`, `item_category.xml`, `item_channel.xml`, `item_channel_grid.xml`, `live_bg_*.xml`):**
  - إزالة اللون الرمادي بالكامل واعتماد الأسود الخالص `#000000`، وتقسيم الشاشة بنظافة (`43%` باقات يساراً | خط فاصل `1dp` | `57%` قنوات يميناً) مع رأس `● LIVE TV [count]`، إبراز القسم النشط باللون الأحمر وشريط جانبي أحمر، وإضافة [`LiveBrandLogoResolver.kt`](app/src/main/java/com/primeott/app/presentation/livetv/LiveBrandLogoResolver.kt) لتوليد شعارات باقات وقنوات مميزة وواضحة تلقائياً عند فراغ شعار البانل.
- [x] **3. Official TMDB Platform Logos & True Full-Screen `StreamingPlatformActivity` (`StreamingPlatformHub.kt`, `activity_streaming_platform.xml`, `AndroidManifest.xml`, `res/drawable-nodpi/ic_platform_*.png`):**
  - استبدال الرسم اليدوي بـ 9 شعارات أصلية رسمية مجمّعة من TMDB (`NETFLIX`, `HBO Max`, `Disney+`, `Prime Video`, `Apple TV+`, `Paramount+`, `Hulu`, `SHAHID`, `Crunchyroll`).
  - تحويل شاشة المنصة من `Dialog` إلى **`StreamingPlatformActivity`** حقيقية Edge-to-Edge بملء الشاشة الكامل على جميع الهواتف والتابلت وAndroid TV، مع خلفية سوداء تتلاشى من لون المنصة في الأعلى، شارة تقييم بنجمة ذهبية `★`، وشبكة بوسترات متناسقة بنسبة `2:3` مضبوطة ديناميكياً حسب عرض الشاشة.
- [x] **4. Home Hero Carousel 3D Tilt & Original Buttons Restored (`fragment_home.xml`, `AppSectionsFragments.kt`):**
  - استرجاع أزرار `Watch Now` البيضاء الفاخرة وزر المفضلة الزجاجي الأصلي كما طلب المالك، مع إعادة التأثير الثلاثي الأبعاد المائل للبطاقتين اليمنى واليسرى في بانر الرئيسية (`rotation` + `rotationY` + `translationY`) ومنع `ScrollView` من سرقة السحب الأفقي لتجربة سحب ناعمة جداً بإصبع واحد.

---

## REYZO v3.3.3 — WatchRoom Movie-Player Overlay, Cleaned Room Options, Live TV Landscape Fix & Admin Panel v3.4 Polish COMPLETED ✅
- **Branch:** `cleanup/restructure`
- **Current App Version:** `v3.3.3` (`versionCode = 32`)
- **Admin Panel URL (Production Cloudflare Pages):** https://reyzo-admin.pages.dev
- **Unified Standalone API URL (Cloudflare Workers):** `https://reyzo-api.reyzo-app.workers.dev`
- **APK Signing SHA-1 (Official Signed Original Key via GitHub Actions):** `7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`
- **Direct APK Link (Official Signed GitHub Release — جاهز لـ `update_url`):** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.3.3/REYZO-v3.3.3.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v3.3.3
- [x] **1. Unified Movie-Player Top Overlay in WatchRoom (`WatchRoomPlayerUI.kt`, `WatchRoomActivity.kt`, `WatchRoomsFragment.kt`, `AndroidManifest.xml`):**
  - اعتماد نفس تصميم وشريط التحكم العلوي الموجود في مشغّل الأفلام (`MovieInlinePlayerController`) داخل غرفة المشاهدة الجماعية: عنوان الفيلم على اليسار + الأزرار الزجاجية الأربعة على اليمين (**السيرفر** بأيقونة السيرفرات، **الجودة** بشارة `4K/FHD/HD/SD`، **الترجمة `CC`**، و**صورة داخل صورة `PiP`** حقيقي مع تفعيل `supportsPictureInPicture="true"` على `WatchRoomActivity` و`MainActivity`).
  - الإبقاء على أزرار الوسط (`-15s` / `Play-Pause` / `+15s`) وشريط التقدم وزر ملء الشاشة مع دعم كامل لتركيز ريموت Android TV (`DeviceDisplayUtils.attachTvFocusEffect`) والحفاظ الكامل على إصلاح لوحة المفاتيح (`KeyboardInsetsHelper`).
- [x] **2. Cleaned `Options du salon` BottomSheet (`WatchRoomDialogs.kt`, `WatchRoomActivity.kt`):**
  - حذف الأزرار الأربعة المكررة (`Serveur`, `Qualité`, `Sous-titres`, `Image dans l'image / PiP`) من نافذة خيارات الغرفة بعد نقلها لشريط المشغّل العلوي.
  - تنسيق الخيارات الخمسة الخاصة بالغرفة فقط (**Son**, **Synchroniser**, **Changer le film**, **Partager**, **Paramètres**) في صفّين متوازنين (`3 + 2`) مع زر **Quitter le salon** ودعم D-Pad كامل باللغات الثلاث (AR / FR / EN).
- [x] **3. Hide Bottom Navigation Bar in Live TV Landscape & Fullscreen (`LiveTvFragment.kt`, `MainActivity.kt`):**
  - إصلاح السبب الجذري لظهور شريط التنقل السفلي فوق مشغّل القنوات المباشرة في الوضع الأفقي: تحديث `MainActivity.ensureBottomNavState()` لاحترام حالة `LiveTvFragment.isFullscreenOrLandscape()` عند أي حدث Insets أو دوران، مع تدوير سلس تلقائي لإخفاء الشريط السفلي بالكامل (`View.GONE`) في الوضع الأفقي وإعادته (`View.VISIBLE`) عند العودة للوضع العمودي.
- [x] **4. Admin Panel v3.4 Reorganization & Rate-Limit-Free GitHub Release Sync (`reyzo-api/src/admin.js`, `reyzo-admin/index.html`, `app.js`, `styles.css`, `i18n.js`, `_headers`):**
  - **إصلاح جذري لزر «جلب آخر إصدار من GitHub»:** استبدال الاعتماد الحصري على `api.github.com` (الذي كان يضرب حد 403 Rate Limit على IPs Cloudflare Workers المشتركة) بجلب مباشر بلا حدود عبر `/releases/latest` + `/releases/expanded_assets/<tag>` + قراءة `versionCode` و`versionName` الحقيقيين مباشرة من `app/build.gradle.kts` مع فحص تلقائي فوري لصحة رابط الـ APK (`HTTP 200` + الحجم بالميغابايت).
  - **إعادة تقسيم وتنسيق لوحة التحكم:** تقسيم **إعدادات التطبيق** إلى **4 تبويبات منظّمة** (**التحديث والإصدارات**، **الصيانة والإعلانات والبانر**، **الميزات والدعم والتواصل**، **خادم البث Xtream**) مع شريط حفظ سفلي عائم (`sticky`), تقسيم لوحة الإحصائيات إلى 3 نطاقات واضحة مع لمسات لونية لكل بطاقة KPI، دعم كامل للغات الثلاث (AR / EN / FR)، والنشر المباشر على الإنتاج (`https://reyzo-admin.pages.dev`).

---

## REYZO v3.3.4 — Cloudflare Live Usage Monitor, Bulk IPTV Server Swap & Live TV Player Polish COMPLETED ✅
- **Branch:** `cleanup/restructure`
- **Current App Version:** `v3.3.4` (`versionCode = 33`)
- **Admin Panel URL (Production):** https://reyzo-admin.pages.dev
- **API URL (Cloudflare Workers):** `https://reyzo-api.reyzo-app.workers.dev`
- **APK Signing SHA-1 (Official Signed Original Key via GitHub Actions):** `7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`
- **Direct APK Link (Official Signed GitHub Release — جاهز لـ `update_url`):** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.3.4/REYZO-v3.3.4.apk
- **GitHub Release:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/tag/v3.3.4
- [x] **1. Real Cloudflare Daily Usage Monitor (`reyzo-api/src/admin.js`, `reyzo-api/src/index.js`, `reyzo-admin/app.js`, `index.html`, `styles.css`):**
  - ربط `reyzo-api` مباشرة مع **Cloudflare GraphQL Analytics API** (`workersInvocationsAdaptive` + `d1AnalyticsAdaptiveGroups`) عبر أسرار Worker المشفّرة (`CF_ACCOUNT_ID` و`CF_API_TOKEN`) مع كاش `25s` لجلب الطلبات الحقيقية اليومية لـ Workers وقراءات/كتابات D1، بالتوازي مع عدّاد يومي دائم محفوظ في جدول D1 (`daily_usage_metrics`) وتخزين `RoomHubDO` (مع إبقاء **Workers KV** على `0%` — Zero-KV).
  - إصلاح اتجاه الأرقام في الواجهة العربية RTL (`dir="ltr"` + `.mono-ltr` + `toLocaleString("en-US")`) لتظهر بدقة (`313 / 100,000 req` و`482 rows • 26,613 reads • 10 writes`) بدون انقلاب.
- [x] **2. Live TV Recovery Tools in Admin Panel (`reyzo-api/src/content.js`, `reyzo-admin/content-ui.js`, `api.js`, `index.html`, `i18n.js`):**
  - تنظيم شريط أدوات إدارة المحتوى في بطاقة أدوات واضحة وإضافة أداة **«استبدال خادم البث للكل» (`POST /api/admin/channels/bulk-replace-server` + `GET /api/admin/channels/hosts`)** لتبديل خادم IPTV/خط Xtream المتوقف عبر كل القنوات بضغطة واحدة.
  - التشخيص المؤكّد لتوقف القنوات الحالية: الخادم الموجود في روابط D1 (`alfaiptv.live:8080`) متوقف بالكامل (`Connection timed out` على كل المنافذ) واشتراك `kwick.cc:8080` منتهي الصلاحية (`Expired`).
- [x] **3. Live TV Player & Reconnect Overlay Polish (`PlayerReconnectOverlay.kt`, `LiveTvFragment.kt`, `LiveTvPlayerEngine.kt`):**
  - إصلاح انضغاط بطاقة إعادة الاتصال (`Con / Reco`) بتحديد `minimumWidth = 236dp` ومنع تداخل `liveBufferingCard` خلفها، وإزالة تكرار شارة الجودة (`4K • 4K` ← `4K`).
  - تمرير `--http-user-agent=IPTVSmartersPlayer` و`--http-forward-cookies` على مستوى `LibVLC` العام مع تبديل تلقائي بين `.ts` و`.m3u8` عند إعادة المحاولة الثانية.

---

## REYZO v3.3.5 (`versionCode = 34`) — Luxury OLED Watch Together Lobby Redesign ✅
- **Date:** 2026-12-26
- **Branch:** `cleanup/restructure`
- **APK Release:** `https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.3.5/REYZO-v3.3.5.apk` (موقّع رسمياً بالمفتاح الأصلي عبر GitHub Actions `SHA-1: 7E:A8:94:...`)
- [x] **1. توحيد هوية OLED السوداء السينمائية (`wt_bg_screen.xml`, `wt_bg_glass_card.xml`, `wt_bg_lobby_hero_card.xml`):**
  - تحويل خلفية واجهة `Regarder ensemble` إلى أسود OLED خالص (`#000000`) مع توهج قرمزي علوي خفيف يطابق الشاشة الرئيسية و`Live TV`.
- [x] **2. شريط الأصدقاء المتصلين (Stories-Style Strip) + النبض الحي في الهيدر (`WatchLobbyManager.kt`, `activity_watch_room.xml`):**
  - عرض دوائر الأصدقاء المتصلين الآن (حلقة خضراء متوهجة للمتصلين، وحلقة قرمزية مع `▶` للانضمام بنقرة واحدة لصديق داخل غرفة) + دائرة `+ أصدقاء` مع شارة عداد الطلبات والدعوات المعلقة + نبض أخضر حي في الهيدر (`X متصل • Y غرفة نشطة`).
- [x] **3. بطاقة VIP Cinema Hero المزدوجة + صف «اقتراحات للسهرة» بنقرة واحدة (`QuickPartyPicksAdapter`):**
  - استبدال الصندوق الفارغ القديم ببطاقة Hero فاخرة بزرّي إطلاق سريعين (**`🎬 فيلم / مسلسل`** يفتح منتقي الأفلام فوراً، و**`📺 بث مباشر`** يفتح تبويب القنوات فوراً) + زر ثانوي للانضمام بالرمز.
  - إضافة صف أفقي لأشهر أفلام TMDB مع تقييم `★` وزر **`▶ Party`** ينشئ غرفة سهرة ويبدأ تشغيل الفيلم فوراً بنقرة واحدة.
- [x] **4. ترقية بطاقات الغرف النشطة + الرصد الذكي للحافظة + نافذة OTP من 6 خانات (`ActiveRoomsAdapter`, `WatchRoomDialogs.kt`):**
  - بطاقات الغرف النشطة تعرض خلفية بوستر الفيلم/القناة مع تدرج سينمائي داكن، شارة `● LIVE`، نوع المحتوى، رمز الغرفة، صورة المضيف، وعداد الحاضرين.
  - إزالة الشريط السفلي المزدحم فوق شريط التنقل العائم واستبداله بنافذة سفلية عصرية بـ **6 خانات OTP** + زر **«لصق الرمز»** + شريط ذكي يظهر تلقائياً عند وجود رمز غرفة (`#XXXXXX` أو رابط دعوة) في الحافظة.
  - مطابقة 100% للغات الثلاث (`AR` / `FR` / `EN` — 502 مفتاح ترجمة) مع دعم كامل لتنقل الريموت (Android TV D-Pad) والحفاظ على إصلاح لوحة المفاتيح (`KeyboardInsetsHelper`).

---

## REYZO v3.3.6 (`versionCode = 35`) — Watch Together 10/10 Polish & In-Room Add Friend ✅
- **Date:** 2026-12-26
- **Branch:** `cleanup/restructure`
- **APK Release:** `https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.3.6/REYZO-v3.3.6.apk` (موقّع رسمياً بالمفتاح الأصلي عبر GitHub Actions `SHA-1: 7E:A8:94:...`)
- [x] **1. إضافة صديق مباشرة من داخل الغرفة (`WatchRoomDialogs.showParticipantManagementDialog` + `WatchRoomActivity.openParticipantDialog`):**
  - عند الضغط على صورة أي مشارك أو رسالته في الدردشة أو اسمه في قائمة الحاضرين، تظهر بطاقة تفاعلية فاخرة تحتوي صورته و`@handle` وزر **`➕ إضافة إلى الأصدقاء`** الذكي (يعرف تلقائياً إذا كان صديقاً بالفعل `✓` أو تم إرسال طلب `⏳`) ويرسل طلب الصداقة فوراً عبر `FriendsManager.sendFriendRequest`.
- [x] **2. إظهار «Idées de soirée» فوق الطية + تدرج تلاشي سفلي ناعم (`wt_bg_bottom_fade.xml`):**
  - ضغط وتنسيق بطاقة VIP Cinema Hero + إزالة تكرار زر الكود الثالث وأيقونة الأصدقاء المكررة في الهيدر + إخفاء شرائح الفلترة تلقائياً عند وجود 0 غرف نشطة.
  - إضافة طبقة تلاشي سوداء ناعمة (Velvet Bottom Fade) فوق شريط التنقل العائم.
- [x] **3. شريط أصدقاء تفاعلي بألوان أفاتار متدرجة + دعوة بنقرة واحدة (`showFriendQuickActionSheet`):**
  - ألوان تدرّج فاخرة ومميزة لكل صديق بدون صورة + نقطة اتصال خضراء بحد أسود حاد (`wt_bg_online_dot_cutout.xml`) + نبض حي متحرك.
  - الضغط على أي صديق متصل يفتح قائمة سريعة بـ **`🎬 دعوة <الاسم> إلى غرفة جديدة`** ينشئ الغرفة ويرسل له الدعوة تلقائياً بنقرة واحدة.
- [x] **4. بحث شامل فوري + صف «قنوات ومباريات مباشرة» بنقرة واحدة (`QuickLiveChannelsAdapter`, `LobbyInstantSearchAdapter`):**
  - شريط البحث يبحث لحظياً في الغرف النشطة + أفلام TMDB + القنوات المباشرة مع زر **`▶ Party`** للتشغيل الفوري.
  - صف أفقي جديد لأهم القنوات الرياضية والمباشرة (`beIN`, `SSC`, `CANAL+`...) يفتح غرفة بث مباشر بنقرة واحدة.
- [x] **5. دقة المفرد/الجمع باللغات الثلاث (520 مفتاح ترجمة) + ذكاء ذاكرة الحافظة:**
  - إصلاح `1 ami` / `1 friend` / `صديق واحد` مقابل الجمع في كل اللغات + عدم اقتراح رمز الغرفة التي أنشأها أو غادرها المستخدم للتو.

---

## REYZO v3.3.7 (`versionCode = 36`) — Public Rooms Visibility, In-Room Participants Add Friend + Kick/Ban & Visual 10/10 Polish ✅
- **Date:** 2026-12-26
- **Branch:** `cleanup/restructure`
- **APK Release:** `https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.3.7/REYZO-v3.3.7.apk` (موقّع رسمياً بالمفتاح الأصلي عبر GitHub Actions `SHA-1: 7E:A8:94:...`)
- **Backend Deployed:** `reyzo-api` (`d96362c9-05a9-4f71-9172-7acb99eb917f`) على `https://reyzo-api.reyzo-app.workers.dev`
- [x] **1. إصلاح قائمة المشاهدين (`Participants`) + إضافة صديق مباشرة + طرد (Kick) وباند دائم (Ban) على السيرفر (`reyzo-api`, `WatchRoomAdapters.kt`, `WatchRoomDialogs.kt`, `WatchRoomActivity.kt`):**
  - إضافة زر **`+ إضافة`** المباشر داخل كل صف في نافذة المشاهدين (`ParticipantsAdapter`) مع تحوله الفوري لـ `⏳` أو `✓`، وجعل الضغط على أي دائرة مشارك أعلى الدردشة يفتح بطاقة إدارته مباشرة.
  - إضافة زرّي **`🚪 طرد (Kick)`** و**`🚫 باند (Ban)`** جنباً إلى جنب لصاحب الغرفة، مع إخراج فوري عبر WebSocket (`USER_KICKED`) وحظر فعلي في `RoomHubDO` (`banned_ids` + `banned_handles`) يمنع المحظور من إعادة الدخول للغرفة نهائياً (`HTTP 403 banned`).
- [x] **2. استعادة وإبراز قسم «الغرف العامة المفتوحة» ومحتواها بشكل دائم (`activity_watch_room.xml`, `WatchLobbyManager.kt`, `WatchRoomSyncClient.kt`):**
  - إبقاء شرائح الفلترة (`Tout / Publiques / Films / Chaînes TV`) وعنوان **«الغرف العامة المفتوحة»** مع العداد الحي ظاهرة دائماً، مع مزامنة `content_poster` لحظياً عند اختيار فيلم ليظهر البوستر واسم الفيلم/القناة داخل بطاقة الغرفة العامة.
- [x] **3. اللمسات البصرية الخمس النهائية:**
  - استبدال زر `+ Créer une salle` العريض بدائرة قرمزية `40dp` (`+`) لحل قصّ عنوان `Regarder ensemble` نهائياً.
  - إعطاء الأولوية للأفلام الصادرة فعلياً (`Popular` / `Top Rated` ≤ 2025) في «Idées de soirée» لضمان تشغيل فوري حقيقي.
  - تحويل أزرار `▶ Party` على البوسترات والقنوات إلى أزرار زجاجية فاخرة بإطار قرمزي (`wt_bg_party_pill_glass.xml`) + تعميق التدرج أسفل البوستر + توحيد شارة `● DIRECT` باللون الزمردي (`wt_bg_live_pill_green.xml`) + رفع وضوح صور الأصدقاء غير المتصلين إلى `0.86`.

---

## REYZO v3.3.8 (`versionCode = 37`) — Watch Together 3.3.7 Live TV Aesthetic, Panel-Controlled Logos + Unified Standard Fallbacks, LibVLC Shrink Glitch Root-Cause Fix & True Phone-Fitted Fullscreen ✅
- **Date:** 2026-12-26
- **Branch:** `cleanup/restructure`
- **APK Release:** `https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.3.8/REYZO-v3.3.8.apk` (موقّع رسمياً بالمفتاح الأصلي عبر GitHub Actions `SHA-1: 7E:A8:94:...`)
- [x] **1. توحيد خلفية وهوية Live TV مع Watch Together 3.3.7 (`fragment_live_tv.xml`, `item_category.xml`, `item_channel.xml`, `item_channel_grid.xml`, `live_bg_*.xml`):**
  - اعتماد نفس الخلفية الفاخرة `@drawable/wt_bg_screen` (`#0C070A -> #040406 -> #000000` مع التوهج القرمزي العلوي) + تلاشي سفلي مخملي `@drawable/wt_bg_bottom_fade` فوق شريط التنقل العائم.
  - ترقية بطاقة «يُعرض الآن» لتتطابق مع `@drawable/wt_bg_live_quick_card`، وشريط البحث مع `@drawable/wt_bg_pill_input`، وشارات البث المباشر باللون الزمردي `@drawable/wt_bg_live_pill_green`، مع تقسيم نظيف شفاف (`42%` باقات | `58%` قنوات).
- [x] **2. شعارات البانل أولاً + شعار قياسي موحّد للباقات وآخر للقنوات (`LiveTvAdapters.kt`, `OttRepository.kt`, `ic_live_category_default.xml`, `ic_live_channel_default.xml`, `live_bg_logo_frame.xml`):**
  - حذف مولّد الشعارات اليدوية (`LiveBrandLogoResolver.kt`) نهائياً، وتحصين قراءة `icon_url`/`iconUrl` للباقات و`logo_url`/`logoUrl`/`logo` للقنوات من لوحة التحكم مع عرضها بـ `fitCenter` داخل إطار زجاجي أنيق بدون قصّ.
  - عند فراغ الشعار في البانل يُعرض شعار Vector قياسي واحد نظيف لجميع الباقات (`ic_live_category_default`) وشعار قياسي واحد نظيف لجميع القنوات المباشرة (`ic_live_channel_default`).
- [x] **3. الإصلاح الجذري لمشكلة تقلّص فيديو LibVLC (`LiveTvPlayerEngine.kt`, `LiveTvFragment.kt`):**
  - تفعيل `mp.setUseOrientationFromBounds(true)` لمنع `VideoHelper` من عكس العرض والارتفاع (`sw <-> sh`) داخل المشغّل العمودي 16:9، وإعادة تعيين أبعاد حاوية `VLCVideoLayout` الداخلية إلى `MATCH_PARENT` مع `syncVideoSurfaceNow()` عند كل تغيير في أبعاد الحاوية أو `Vout` أو التدوير (مع الحفاظ على كل تحسينات `v3.3.4`).
- [x] **4. إخفاء الشريط السفلي نهائياً في Fullscreen + أداة ضبط حجم الشاشة للهاتف (`LiveTvFragment.kt`, `MainActivity.kt`, `strings.xml` AR/FR/EN):**
  - إضافة حماية `manualFullscreenLockUntilMs` لمنع إلغاء Fullscreen أثناء التدوير، تفعيل `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES` لملء منطقة النوتش/ثقب الكاميرا بالكامل، وتشديد إخفاء `floatingBottomBar` في `MainActivity.kt` عبر جميع أحداث `onConfigurationChanged` والـ Insets.
  - إضافة **5 أوضاع لحجم شاشة البث** في ملء الشاشة (**أصلي Fit**، **ملء الهاتف Fill** الافتراضي بكامل أبعاد شاشة الهاتف، **تكبير Zoom**، **16:9**، **4:3**) مع نافذة اختيار فورية وإشعار HUD مركزي وحفظ تلقائي لخيار المستخدم باللغات الثلاث (`AR / FR / EN`).

---

## REYZO v3.3.9 (`versionCode = 38`) — Watch Together OLED Unification (Live + Account), Panel-Only Logos, Marquee & Global Scroll-Shrinking Bottom Bar COMPLETED ✅
- **Date:** 2026-12-26
- **Branch:** `cleanup/restructure`
- **APK Release:** `https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.3.9/REYZO-v3.3.9.apk` (موقّع رسمياً بالمفتاح الأصلي عبر GitHub Actions `SHA-1: 7E:A8:94:...`)
- [x] **1. توحيد خلفية Watch Together 3.3.7 على Live TV وصفحة الحساب (`fragment_profile_settings.xml`, `fragment_live_tv.xml`, `live_bg_wt_surface.xml`, `MainActivity.kt`):**
  - استبدال `wt_bg_hero_cinema` بـ `@drawable/wt_bg_screen` في شاشة الحساب (`fragment_profile_settings.xml`).
  - وضع خلفية `@drawable/live_bg_wt_surface` (مطابقة 100% لـ `wt_bg_screen`: أسود OLED `#000000` + التوهج القرمزي العلوي `#34E50914`) مباشرة على الحاوية أسفل المشغّل (`liveBelowPlayerSurface`) حتى لا يحجب المشغّل التوهج القرمزي، مع إزالة كل الألوان الرمادية/المزرقّة من البطاقات والفلاتر وخلفية التبويب (`Color.BLACK`).
- [x] **2. شعارات البانل فقط بحجم أصغر (بدون أي أيقونة افتراضية عند الغياب) + خط أصغر وتحريك Marquee تلقائي (`item_category.xml`, `item_channel.xml`, `item_channel_grid.xml`, `LiveTvAdapters.kt`, `LiveTvFragment.kt`):**
  - إضافة دالة `loadPanelLogoOrHide` بحماية `container.tag`: تعرض شعار البانل فقط بحجم مصغّر (`24dp` للباقات، `26dp` للقنوات، `28dp` للبطاقة أسفل المشغّل) وتخفي إطار الشعار بالكامل (`View.GONE`) إذا لم يوجد شعار في البانل أو فشل تحميله.
  - تصغير خط أسماء الباقات (`11.5sp`) والقنوات (`12sp` قائمة / `11.5sp` شبكة) وتفعيل حركة النص الأفقية التلقائية (`ellipsize="marquee"`, `marqueeRepeatLimit="marquee_forever"`, `isSelected = true`) للأسماء الطويلة.
- [x] **3. تنظيم تقسيم الباقات والقنوات والفاصل العمودي + بطاقة معلومات فاخرة بدون أي نصوص ثابتة (`fragment_live_tv.xml`, `live_bg_now_playing_wow.xml`, `live_bg_split_divider.xml`, `LiveTvPlayerEngine.kt`, `LiveTvFragment.kt`):**
  - تنظيم التقسيم إلى `38%` باقات / `62%` قنوات برؤوس متوازية وفاصل عمودي متوهج (`live_bg_split_divider`).
  - إعادة تصميم بطاقة القناة أسفل المشغّل (`live_bg_now_playing_wow`) وإزالة جميع النصوص الثابتة (`VLC • HW/SW`, `Server 1`, `HD` الوهمي) لتعرض فقط شارة `LIVE` الزمردية وجودة البث الفعلية المكتشفة (`4K` / `FHD` / `HD` / `SD`) بلون مميز عند توفرها.
- [x] **4. تصغير الشريط السفلي تلقائياً عند التمرير في كل شاشات التطبيق (`MainActivity.kt`, `activity_main.xml`, `AppSectionsFragments.kt`, `LiveTvFragment.kt`, `WatchRoomsFragment.kt`, `ProfileFragment.kt`):**
  - إضافة نظام `attachBottomBarScrollBehavior` / `setBottomBarCompact` في `MainActivity.kt` وربطه بشاشات **Home** و**Library (Movies & Series)** و**Live TV** و**Watch Together** و**Account**، ليصغر الشريط السفلي بسلاسة أثناء التمرير للأسفل ويعود لحجمه الكامل تلقائياً عند الصعود أو التوقف عن التمرير (مع تعطيله تلقائياً على Android TV).

---

## REYZO v3.4.0 (`versionCode = 39`) — Instant Catalog Sync, Bulk Clear Safety Tools, VOD Sources & Subtitles Panel Fix & Full REYZO AI Suite ✅
- **Date:** 2026-12-26
- **Branch:** `cleanup/restructure`
- **Official Signed APK Release:** `https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.4.0/REYZO-v3.4.0.apk`
- **Signing SHA-1 (Official Original Key via GitHub Actions):** `7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`
- **Backend Deployed:** `reyzo-api` v3.4.0 (`1208ecfb-5eff-4e76-b653-4cce3aaedc21`) على `https://reyzo-api.reyzo-app.workers.dev` (Zero-KV D1 + Durable Objects + Cloudflare Workers AI + Gemini 2.5 Flash Auto-Upgrade)
- **Admin Panel Deployed:** `reyzo-admin` على `https://reyzo-admin.pages.dev` (`8cf307f8.reyzo-admin.pages.dev`)
- [x] **1. Instant Sync (`catalog_version`) & Zero-Stale Cache (`reyzo-api`, `SmartCacheManager.kt`, `SessionManager.kt`, `OttRepository.kt`, `LiveTvFragment.kt`):**
  - تنفيذ ترحيل D1 `005_instant_sync_subtitles_and_ai.sql` على `reyzo-db` (`15 tables`).
  - تفعيل ترويسة `Cache-Control: no-store, no-cache, must-revalidate` في `reyzo-api` + إضافة `GET /api/v2/catalog-version` وتحديث `catalog_version` فورياً في D1 عند كل إضافة/تعديل/حذف/استيراد/مسح.
  - تمرير `catalog_version` تلقائياً ضمن نبضة `/friends/heartbeat` كل `6s` وفي `/api/app/config`، وتقليص نافذة الكاش الطازج في `SmartCacheManager` إلى `20s` مع مستمع حي (`SessionManager.addCatalogSyncListener`) وفحص فوري عند فتح `LiveTvFragment` لتحديث القنوات والأفلام لحظياً دون إعادة تشغيل التطبيق.
- [x] **2. Bulk Clear Safety Tools + VOD Movie Sources & Subtitles Fix (`reyzo-api/src/content.js`, `reyzo-admin/index.html`, `content-ui.js`, `api.js`, `styles.css`, `i18n.js`):**
  - إضافة **`DELETE /api/admin/channels/clear-all`** (مع خيار مسح الأقسام أيضاً) و**`DELETE /api/admin/vod-overrides/clear-all`** مع نافذة تأكيد أمان (`confirmBulkClearModal`) وتحديث فوري لـ `catalog_version`.
  - إضافة عمود `custom_subtitles_json` في `vod_overrides` وإعادة إظهار حقول **مصادر الأفلام (`vodStreamsList`)** و**الترجمة المخصّصة (`vodSubtitlesList` — SRT/VTT باللغات AR/FR/EN/ES/TR/DE)** كاملة في نافذة VOD بالبانل، مع إرجاع ترجمات الإدارة بأولوية قصوى في `GET /api/v2/subtitles` و`GET /api/v2/vod-stream`.
- [x] **3. Full `REYZO AI` Suite — Backend + Admin + Android (`reyzo-api/src/ai.js`, `ReyzoAiRepository.kt`, `ReyzoAiActivity.kt`, `AppSectionsFragments.kt`, `ContentDetailActivity.kt`, `WatchRoomDialogs.kt`):**
  - **Backend Zero-KV على D1:** محرّك **Cloudflare Workers AI** (`Llama 3.3 70B` / `Qwen 2.5`) افتراضياً مجاناً، مع تحوّل تلقائي إلى **Gemini 2.5 Flash** فور وجود `GEMINI_API_KEY` في Cloudflare Secrets، مع حد استخدام يومي لكل مستخدم في D1 (`ai_usage_daily`)، كاش ذكي (`ai_response_cache`)، مطابقة حقيقية مع **TMDB**، ميزة **«صف الفيلم اللي نسيت اسمه»** (تفهَم الدارجة الجزائرية والعربية والفرنسية والإنجليزية)، ومطابقة **القنوات المباشرة** من كتالوج D1.
  - **Admin Panel:** إضافة بطاقة تحكم **`✦ REYZO AI`** في إعدادات التطبيق لتفعيل/تعطيل الميزة وتحديد الحد اليومي للرسائل لكل مستخدم.
  - **Android OLED UI (AR/FR/EN + Phone & Android TV D-Pad):**
    - زر متوهّج **`✦ AI`** في هيدر الرئيسية وداخل نافذة البحث يفتح شاشة محادثة **`ReyzoAiActivity`** بأزرار المزاج السريعة + بطاقات TMDB حقيقية بزرّي **`▶ شاهد الآن`** و**`🎉 سهرة جماعية`** + بطاقات القنوات المباشرة **`▶ شاهد البث`**.
    - صف **`✦ مختار لك بالذكاء الاصطناعي`** في الشاشة الرئيسية يقرأ المفضلة والمشاهدات الأخيرة محلياً.
    - زر **`✦ ملخص بدون حرق وأفلام مشابهة`** داخل `ContentDetailActivity` يعرض ملخصاً بدون حرق + تقييم ملاءمة العائلة + 3 أفلام مشابهة حقيقية قابلة للتشغيل الفوري.
    - زر **`✨ اقترح فيلم للسهرة`** داخل منتقي الأفلام في `Watch Together` يعطي 3 ترشيحات سهرة فورية للاختيار بضغطة واحدة.

---

## REYZO v3.4.1 (`versionCode = 40`) — AI UI Luxury Upgrade, Detail Auto-Peek, Auto Device Language, LibVLC Watch Together & Admin Multi-Quality Sources COMPLETED ✅
- **Current Version:** `v3.4.1` (`versionCode = 40`) — Signed with original key via GitHub Actions (`SHA-1: 7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`)
- **Direct APK Link:** `https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.4.1/REYZO-v3.4.1.apk`
- **Admin Panel Deployed:** `reyzo-admin` على `https://reyzo-admin.pages.dev` (`a837fd8d.reyzo-admin.pages.dev`)
- [x] **1. إصلاح شريط الدردشة وتطوير واجهة `✦ REYZO AI` بالكامل (`ReyzoAiActivity.kt`):**
  - إصلاح جذري لاختفاء خانة الكتابة وزر الإرسال خلف شريط التنقّل السفلي (`3-button nav` / `gesture nav` / الكيبورد) على جميع الهواتف والأحجام عبر `WindowInsetsCompat` (`maxOf(ime.bottom, systemBars.bottom)`) + `displayCutout` + fallback ذكي لهواتف MIUI/OneUI/ColorOS + توسيط تلقائي للتابلت وAndroid TV (`maxWidth = 660dp`).
  - ترقية بصرية شاملة: رأس أنيق في سطر واحد + شاشة ترحيب OLED متحركة مع كرة متوهجة نابضة `✦` و4 بطاقات Bento تفاعلية سريعة + شريط المزاج + شارة وضع «صف الفيلم» + زر نسخ الردود `⧉` + شريحة متابعة **`✨ اقترح المزيد`** + شارة التقييم الذهبية `★` فوق بوستر بطاقات TMDB.
- [x] **2. نقل زر الذكاء الاصطناعي في صفحة الفيلم/المسلسل للأعلى بجانب المفضلة مع حركة تلميح تلقائية (`activity_content_detail.xml`, `ContentDetailActivity.kt`):**
  - إزالة الزر العريض أسفل أزرار التشغيل ووضع زر `✦` متوهّج مدمج بجوار زر المفضلة (`btnFavBox`) في أعلى الشاشة.
  - عند الدخول لأي فيلم أو مسلسل، يتمدّد الزر تلقائياً بسلاسة بعد `750ms` ليكشف وظيفته (`ملخص بدون حرق` / `Spoiler-Free AI` / `Résumé IA`) لمدة `3.4s` ثم ينغلق بسلاسة إلى دائرة `✦` أنيقة.
- [x] **3. اعتماد لغة الهاتف تلقائياً عند أول فتح للتطبيق (`SessionManager.kt`):**
  - إضافة `detectDeviceLanguage()` بحيث يقرأ التطبيق لغة النظام تلقائياً (`ar` / `fr` / `en`) عند أول تشغيل دون الحاجة لتغييرها يدوياً، مع بقاء خيار تغيير اللغة من الإعدادات يعمل كالمعتاد.
- [x] **4. تطبيق مشغّل البث المباشر المطوّر (`LiveTvPlayerEngine` — LibVLC + FFmpeg) وأوضاع الشاشة الخمسة على `Watch Together` (`activity_watch_room.xml`, `WatchRoomActivity.kt`, `WatchRoomPlayerUI.kt`):**
  - دمج `VLCVideoLayout` ومحرك `LiveTvPlayerEngine` لقنوات البث المباشر داخل غرف المشاهدة الجماعية (مع التبديل التلقائي بين السيرفرات والجودات، ومراقب التجمّد، وفك التشفير الهجين HW/SW)، مع الإبقاء على `PrimePlayerEngine` (ExoPlayer) للأفلام والمسلسلات لمزامنة التوقيت والترجمة بدقة.
  - إضافة أوضاع حجم الشاشة الخمسة (`Fit / Fill / Zoom / 16:9 / 4:3`) مع زر التبديل `⊞` ومؤشر HUD عائم ومزامنة فورية لسطح العرض عند التدوير أو ملء الشاشة.
- [x] **5. تعدد الجودات لكل سورس في لوحة التحكم (`reyzo-admin/content-ui.js`, `styles.css`, `i18n.js`):**
  - ترقية نافذة إضافة/تعديل القناة المباشرة بحيث يحتوي كل سورس (مثلاً `Server 1` / `VIP`) على اسمه ورابطه الافتراضي الاختياري + قسم جودات متعدد (**`+ إضافة جودة`**: `4K / FHD / HD / SD / LOW` + رابط كل جودة) متوافق بالكامل مع `reyzo-api` والتطبيق، مع إضافة هامش سفلي آمن لنوافذ الهاتف لمنع قص أزرار الحفظ والإلغاء.

---

## REYZO v3.4.2 (`versionCode = 41`) — Capsule Pill Live Cards, Circular Panel Logos, Smart Connection-Aware Auto Quality & Custom Vector Controls COMPLETED ✅
- **Date:** 2026-12-26
- **Branch:** `cleanup/restructure`
- **APK Release:** `https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.4.2/REYZO-v3.4.2.apk` (موقّع رسمياً بالمفتاح الأصلي عبر GitHub Actions `SHA-1: 7E:A8:94:...`)
- [x] **1. بطاقات كبسولية دائرية فاخرة للباقات والقنوات مع تباين زجاجي واضح (`live_bg_cat_rail_normal.xml`, `live_bg_cat_rail_active.xml`, `item_category.xml`, `item_channel.xml`, `item_channel_grid.xml`, `LiveTvAdapters.kt`):**
  - تحويل كل بطاقات الباقات والقنوات إلى شكل كبسولة دائرية كاملة (`999dp`): زجاج داكن مصقول بإطار واضح (`#30FFFFFF`) للبطاقات العادية لتبرز القنوات بوضوح تام فوق الخلفية السوداء، وكبسولة قرمزية مشعة (`#EB0B17 -> #B5060F`) مع نص أبيض واضح عند الاختيار أو التشغيل.
  - تحويل جميع شعارات البانل (الباقات، القنوات، وبطاقة القناة المشغّلة) إلى دوائر مثالية تلقائياً عبر `Glide.circleCrop()` وإطار دائري (`live_bg_logo_circle.xml`) حتى لو كانت الصورة الأصلية مربعة أو مستطيلة، مع إخفائها تماماً عند غياب الشعار في البانل.
- [x] **2. اختيار جودة `Auto` ذكي حسب سرعة الإنترنت + إظهار الجودة الحقيقية أسفل المشغّل (`LiveTvPlayerEngine.kt`, `LiveTvFragment.kt`):**
  - إضافة تقدير سرعة الاتصال (`ConnectivityManager` + نوع الشبكة) لاختيار الجودة الأنسب تلقائياً من جودات البانل المتعددة (`4K / FHD / HD / SD / LOW`) في وضع `Auto`، مع خفض تلقائي ذكي للجودة عند التقطيع المستمر (> 5 ثوانٍ) أو الفشل.
  - قراءة وإظهار جودة القناة الحقيقية فوراً بجانب شارة `● LIVE` أسفل المشغّل ومن مسارات `IMedia.VideoTrack` و`currentVideoTrack` وجدول جودات البانل، مع إظهار الجودة المختارة داخل `Auto (FHD)` في نافذة الجودات.
- [x] **3. أيقونات Vector مخصّصة للجودة وإعادة التحميل + إزالة خيار `Video Decoder` اليدوي (`ic_live_quality.xml`, `ic_live_reload.xml`, `fragment_live_tv.xml`, `LiveTvFragment.kt`):**
  - استبدال إيموجي الإعدادات `⚙` ورمز `↻` بأيقونات Vector نظيفة مخصّصة (`ic_live_quality` + شارة الجودة الفعلية، و`ic_live_reload`).
  - إزالة قسم `Video Decoder` اليدوي من واجهة المستخدم مع الإبقاء على التحويل الهجين الذكي التلقائي (`HW -> SW`) في الخلفية ليعمل بسلاسة على جميع الأجهزة.

---

## REYZO v3.4.3 (`versionCode = 42`) — OLED Modern 3-Card Account & Settings, WatchRoom 4 Quick Circles + Settings Gear & REYZO AI Voice Input COMPLETED ✅
- **Current Version:** `v3.4.3` (`versionCode = 42`) — Signed with original key via GitHub Actions (`SHA-1: 7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`)
- **Direct APK Link:** `https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.4.3/REYZO-v3.4.3.apk`
- [x] **1. إعادة تصميم شاشة الحساب والإعدادات (`fragment_profile_settings.xml`, `ProfileSettingsActivity.kt`):**
  - الإبقاء على بطاقة البروفايل العلوية الأنيقة وشريط الإحصائيات النحيف (`Favoris | Historique | Amis`) مع إزالة الزر الأحمر الضخم (`Définir un mot de passe Google`) ونقله كشارة تنبيه وخيار مدمج داخل **`Compte et sécurité`**.
  - دمج كل الإعدادات في **3 بطاقات OLED رئيسية فقط** (`Préférences` • `Compte & Social` • `Support`) بأيقونات موحّدة بأسلوب REYZO OLED (دوائر داكنة + أيقونات فضية/بيضاء ولمسة قرمزية خفيفة).
  - إضافة بطاقة اختصار متوهجة مدمجة لـ **`✦ REYZO AI`** تعرض الحصة المتبقية يومياً، وتصغير زر `Déconnexion` مع إضافة هامش سفلي ديناميكي (`156dp + navBars`) يمنع تداخل شريط التنقل العائم نهائياً، مع دعم D-Pad الكامل لـ Android TV.
- [x] **2. إعادة ترتيب خيارات الغرفة في المشاهدة الجماعية (`activity_watch_room.xml`, `WatchRoomActivity.kt`, `WatchRoomDialogs.kt`):**
  - إضافة 4 أزرار دائرية زجاجية سريعة بجانب عنوان الفيلم/القناة (بنفس تصميم `Live TV`): **الصوت (`Son`)** • **المزامنة (`Synchroniser`)** • **تغيير الفيلم/القناة (`Changer le film`)** • **المشاركة (`Partager`)**.
  - نقل شارة الحالة (`EN PAUSE 1` / `LIVE 1`) أسفل اسم المحتوى مباشرة حتى لا تزاحم الأيقونات الأربعة.
  - تحويل زر الـ 3 نقاط في الرأس العلوي إلى أيقونة **الترس/الإعدادات (`ic_wt_settings`)** لفتح إعدادات الغرفة مباشرة (مع زر `Quitter le salon` للمضيف والضيف) مع الحفاظ الكامل على `KeyboardInsetsHelper`.
- [x] **3. ترقيات إضافية لـ `✦ REYZO AI` (`ReyzoAiActivity.kt`):**
  - إضافة زر **الإدخال الصوتي (`🎤`)** داخل شريط الكتابة (عربي/دارجة/فرنسي/إنجليزي) + حركة ظهور سلسة للردود الجديدة + شريحتي متابعة سريعتين (`✨ اقترح المزيد` و`🔥 أكثر تشويقاً`).

---

## REYZO v3.4.4 (`versionCode = 43`) — Universal In-App Voice Mic (SpeechRecognizer + Cloudflare Whisper) & Flagship Centered OLED Profile Hero COMPLETED ✅
- **Current Version:** `v3.4.4` (`versionCode = 43`) — Signed with original key via GitHub Actions (`SHA-1: 7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`)
- **Direct APK Link:** `https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.4.4/REYZO-v3.4.4.apk`
- **Backend Deployed:** `reyzo-api` (`0825e406`) على `https://reyzo-api.reyzo-app.workers.dev` مع مسار **`POST /api/ai/transcribe`** (Cloudflare Workers AI `@cf/openai/whisper-large-v3-turbo`).
- [x] **1. حل جذري لمشكلة الميكروفون على جميع الأجهزة (`AndroidManifest.xml`, `UniversalVoiceCapture.kt`, `ReyzoAiActivity.kt`, `ReyzoAiRepository.kt`, `VoiceChatManager.kt`, `reyzo-api/src/ai.js`):**
  - إضافة `<queries>` لـ `RecognitionService` و`RECOGNIZE_SPEECH` في `AndroidManifest.xml` (إصلاح رؤية خدمات الصوت على Android 11+).
  - بناء محرك **`UniversalVoiceCapture`** المدمج داخل التطبيق: يلتقط الصوت عبر `SpeechRecognizer` مع شريط Equalizer حي بـ 5 أشرطة متفاعلة مع الصوت، وعند غياب أو فشل خدمة Google على أي هاتف (Xiaomi / HyperOS / Huawei / Samsung) يتحول تلقائياً وبصمت إلى تسجيل 16kHz WAV وإرساله إلى **`POST /api/ai/transcribe`** (Whisper Large v3 Turbo على Cloudflare Workers AI) لدعم الدارجة والعربية والفرنسية والإنجليزية على 100% من الأجهزة.
  - تقوية `VoiceChatManager` داخل المشاهدة الجماعية بآلية fallback تلقائية بين `VOICE_COMMUNICATION -> MIC -> DEFAULT`.
- [x] **2. بطاقة البروفايل المركزية الفاخرة في الإعدادات (`fragment_profile_settings.xml`):**
  - توسيط صورة البروفايل الدائرية (`88dp`) مع الهالة المضيئة وشارة الكاميرا، وتحتها مباشرةً الاسم وبطاقة `@username` القابلة للنسخ وشريط الإحصائيات المدمج (`Favoris | Historique | Amis`) داخل بطاقة OLED Hero واحدة أنيقة، مع وضع زر **`Modifier` / تعديل** في الزاوية العلوية بشكل مرتب ومتوازن.

---

## REYZO v3.4.5 (`versionCode = 44`) — Unified Sender Chat Bubble Colors, Live TV WatchRoom Controls & Freeze Fix, True Multilingual AI (All Spoken & Written Languages) & Arabic RTL Polish COMPLETED ✅
- **Current Version:** `v3.4.5` (`versionCode = 44`) — Signed with original key via GitHub Actions (`SHA-1: 7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73`)
- **Direct APK Link:** `https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.4.5/REYZO-v3.4.5.apk`
- **Backend Deployed:** `reyzo-api` على `https://reyzo-api.reyzo-app.workers.dev`
- [x] **1. توحيد لون فقاعة الدردشة بين المُرسِل والأصدقاء (`WatchRoomAdapters.kt`):**
  - في `ChatAdapter` لم تعد رسائل المُرسِل تظهر بالفقاعة الحمراء العادية فقط، بل تستخدم نفس لوحة الألوان المميّزة (`resolveIncomingTheme`) التي يراها الأصدقاء (مثلاً الأخضر الزمردي لـ `REYZO Owner` والذهبي الفاخر للمضيف) مع الاسم وبقاء محاذاة الرسالة في جهة المُرسِل.
- [x] **2. إصلاح جذري لتجمّد مشغّل القنوات المباشرة والتحكّم فيه داخل غرفة المشاهدة الجماعية (`WatchRoomPlayerUI.kt`, `WatchRoomActivity.kt`, `LiveTvPlayerEngine.kt`):**
  - ربط `touchListener` بـ `watchVlcLayout` و`playerFrameContainer` حتى لا يُقفل المشغّل بعد اختفاء الـ Overlay في القنوات المباشرة.
  - إضافة وضع مخصّص للقنوات المباشرة (`applyMediaModeUI`) يخفي أدوات الأفلام (`-15s`، `+15s`، `CC`، وشريط التوقيت `00:00`) ويُظهر شارة `● LIVE` + زر إعادة التحميل الفوري `↻` مع الحفاظ على السيرفر والجودة وPiP وحجم الشاشة وملء الشاشة.
  - إصلاح `startProgressLoop()` لقراءة حالة `liveTvPlayerEngine` بدلاً من `ExoPlayer` المتوقف، ومنع `applySmartPlaybackDriftCorrection()` من إيقاف/تجميد القناة المباشرة أثناء الاتصال الأولي، وتحديث الحالة فوراً إلى `LIVE` عند أول إطار مع إعادة اتصال نظيفة عند الاستئناف بعد التوقف.
- [x] **3. ذكاء اصطناعي متعدد اللغات بالكامل مهما كانت لغة التطبيق (`reyzo-api/src/ai.js`, `UniversalVoiceCapture.kt`):**
  - إزالة تقييد `language` في Whisper Large v3 Turbo واعتماد التسجيل الصوتي المباشر عبر Whisper كمحرك أساسي ليتم اكتشاف **أي لغة منطوقة (+99 لغة والدارجة وخلط العربية/الفرنسية/الإنجليزية)** تلقائياً مهما كانت لغة واجهة التطبيق.
  - تحديث تعليمات `/api/ai/chat` ليفهم الذكاء الاصطناعي كل اللغات واللهجات (بما فيها الدارجة والعربيزي) ويرد تلقائياً بنفس لغة ولهجة المستخدم.
- [x] **4. لمسات RTL وواجهة البروفايل (`WatchRoomActivity.kt`, `activity_watch_room.xml`, `fragment_profile_settings.xml`):**
  - فرض `LocaleHelper.layoutDirection` على جذر شاشة `Watch Together` مع `viewStart` لعناوين الأقسام لحل تباعد النقطة الحمراء عن النص العربي على الهواتف ذات النظام الفرنسي، والسماح بسطرين لوصف بطاقة `✦ REYZO AI` في البروفايل.

---

## REYZO v3.5.0 (`versionCode = 45`) — Delta Patch Updates + Per-Screen Maintenance Mode COMPLETED ✅
- **Direct Full APK Link (`update_url`):** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.5.0/REYZO-v3.5.0.apk
- **Delta Patch Asset (from `v3.4.5` / `code 44` -> `v3.5.0` / `code 45`):** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.5.0/REYZO-patch-from-44-to-45.patch
- **Update Manifest JSON:** https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/download/v3.5.0/update-manifest.json
- **Live Backend (`reyzo-api`):** `https://reyzo-api.reyzo-app.workers.dev` (Version ID `0283c36b-aba1-444e-9a80-9226ebfb5002`, Zero-KV D1 + Durable Objects)
- **Live Admin Panel (`reyzo-admin`):** `https://reyzo-admin.pages.dev`
- [x] **1. نظام التحديث الذكي بالفروقات (Delta Patch Updates) مع Fallback تلقائي للـ APK الكامل:**
  - **GitHub Actions (`.github/workflows/release-apk.yml`):** يثبّت NDK + CMake + `bsdiff`، يبني `libreyzopatch.so` (`arm64-v8a` & `armeabi-v7a`)، يتحقق من بصمة المفتاح الأصلي (`SHA-1: 7E:A8:94:...`)، يجلب آخر APK رسمي سابق، يولّد ويتحقق ذاتياً (bit-for-bit SHA-256) من ملف `REYZO-patch-from-<OLD>-to-<NEW>.patch`، ويصدر `update-manifest.json` ويرفعها جميعاً معاً على GitHub Releases.
  - **محرك الدمج الأصلي (`app/src/main/cpp/reyzo_bspatch.cpp`, `bzip2/`, `CMakeLists.txt`, `DeltaPatchEngine.kt`):** دمج `BSDIFF40` بتدفّق منخفض الذاكرة (< 2 MB RAM) عبر Native C++ NDK مع fallback نقي بلغة Kotlin (`commons-compress`) والتحقق التام من بصمات `SHA-256`.
  - **محدّث التطبيق (`InAppUpdater.kt`, `SessionManager.kt`):** يتحقق من تطابق `versionCode == patch_from_version_code` وبصمة `patch_base_sha256` للـ APK المثبّت (`sourceDir`) والمساحة الكافية في `cacheDir`، يحمّل الـ Patch الصغير فقط مع شارة خضراء، يدمج ويطابق `full_apk_sha256`، وفي أي حالة عدم تطابق أو فشل يمسح الملفات المؤقتة ويرجع تلقائياً وبصمت إلى تحميل الـ APK الكامل (`full_apk_url`)، مع تنظيف تلقائي لمجلد `cacheDir/updates` عند بدء التشغيل.
  - **الباكند ولوحة التحكم (`reyzo-api/src/admin.js`, `index.js`, `reyzo-admin/`):** تخزين وإرجاع حقول الفروقات ضمن `/api/app/config` و`/api/update` وسجل Rollback، وتطوير زر **«جلب آخر إصدار من GitHub»** ليقرأ `update-manifest.json` وملف `.patch` وجميع بصمات `SHA-256` تلقائياً.
- [x] **2. قفل شاشات معينة أثناء الصيانة (Per-Screen Maintenance Mode — Zero-KV على D1):**
  - **الباكند (`reyzo-api/src/admin.js`):** إضافة `section_maintenance` للأقسام الخمسة (`live_tv`, `movies`, `series`, `watch_together`, `ai_assistant`) مع `enabled` و`message` مخصصة، وبثها لحظياً ضمن `/api/app/config` والـ Heartbeat `liveConfig` مع ترقية `catalog_version` تلقائياً لتطبيق القفل/الفتح فوراً.
  - **لوحة التحكم (`reyzo-admin/index.html`, `app.js`, `i18n.js`):** قسم كامل «وضع الصيانة للأقسام / Maintenance par section» بـ 5 أزرار Toggle مستقلة وحقول رسائل اختيارية باللغات الثلاث (AR/FR/EN).
  - **التطبيق (`SectionMaintenanceOverlay.kt`, `LiveTvFragment.kt`, `AppSectionsFragments.kt`, `ContentDetailActivity.kt`, `WatchRoomsFragment.kt`, `WatchRoomActivity.kt`, `ReyzoAiActivity.kt`):** واجهة صيانة OLED أنيقة تحترم شريط التنقل السفلي (لا تقفل التطبيق بالكامل) وتدعم Android TV (D-Pad) مع زر «إعادة المحاولة / تحديث» وتحديث حي فوري.

---

## Automated Official-Key APK Signing & Release CI/CD (GitHub Actions) COMPLETED ✅
- **Workflow File:** `.github/workflows/release-apk.yml` (**Build & Publish Signed REYZO APK**)
- **Verified Original Keystore SHA-1 Gate:** `7E:A8:94:FD:45:B8:01:C2:E5:1B:1C:00:69:A3:9F:EB:8C:23:71:73` (الـ workflow يتحقق تلقائياً عبر `apksigner` ويفشل فوراً إذا لم تطابق البصمة المفتاح الأصلي).
- **Configured GitHub Repository Secrets (Encrypted — غير موجودة في الكود المصدري إطلاقاً):**
  1. `REYZO_KEYSTORE_B64`
  2. `REYZO_STORE_PASSWORD`
  3. `REYZO_KEY_ALIAS`
  4. `REYZO_KEY_PASSWORD`
  5. `GOOGLE_WEB_CLIENT_ID`
- **دليل إصدار نسخة جديدة رسمياً (لإسلام أو أي مطوّر على المستودع):**
  1. **رفع رقم الإصدار ودفع الكود:**
     - افتح `app/build.gradle.kts` وارفع `versionCode` (مثلاً `30`) و`versionName` (مثلاً `"3.3.1"`).
     - نفّذ `git add` و`git commit` و`git push origin cleanup/restructure`.
  2. **تشغيل البناء والتوقيع التلقائي (بطريقتين — اختر الأنسب):**
     - **الطريقة أ (الأسرع عبر Git Tag):**
       ```bash
       git tag v3.3.1
       git push origin v3.3.1
       ```
     - **الطريقة ب (يدوياً من واجهة GitHub بدون Terminal):**
       - افتح **Actions** → **Build & Publish Signed REYZO APK** → **Run workflow**.
       - اختر الفرع **`cleanup/restructure`** (يمكنك ترك حقل `tag` فارغاً ليقرأ `versionName` تلقائياً من `app/build.gradle.kts`، وإضافة `release_notes` اختيارياً) ثم اضغط **Run workflow**.
  3. **تحديث لوحة التحكم (`reyzo-admin`) بضغطة واحدة:**
     - انتظر دقيقتين حتى يكتمل الـ workflow وينشر ملف `REYZO-vX.Y.Z.apk` الموقّع رسمياً على **GitHub Releases**.
     - افتح https://reyzo-admin.pages.dev → **إعدادات التطبيق** → اضغط **«جلب آخر إصدار من GitHub»** ثم **«فحص الرابط (Test APK)»** ثم **حفظ**.
- **تنبيه أمني:** لا ترفع أبداً ملف `.keystore` أو `.jks` أو `secrets.properties` إلى Git؛ جميع الأسرار محمية داخل **GitHub Repository Secrets** وتُفك مؤقتاً أثناء البناء فقط ثم تُحذف تلقائياً (`if: always()`).


