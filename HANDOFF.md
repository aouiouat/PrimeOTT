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
