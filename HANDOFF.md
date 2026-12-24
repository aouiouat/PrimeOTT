# REYZO v2.7.0 — Handoff & Progress Tracker

- **Branch:** `cleanup/restructure`
- **Base Version / Commit:** `v2.6.0` (`af14dd4`)
- **Target Version:** `v2.7.0` (`versionCode = 17`)
- **Last Updated:** 2026-12-24

## Checklist (REYZO v2.7.0)
- [x] **Task 1:** مؤشرات الدردشة والصوت داخل الغرفة (من يكتب الآن عبر `USER_TYPING`، اسم وصورة كاتب الرسالة على كل الفقاعات، ومن يتكلم صوتياً داخل الدردشة وعلى حلقات المشاركين).
- [x] **Task 2:** وضع ملء الشاشة الكامل عند قلب الهاتف داخل الغرفة (إخفاء كامل للرأس والمشاركين والدردشة وشريط النظام والهوامش مع دعم الشاشات ذات النوتش) + تنبيه دردشة صغير عائم غير مزعج يختفي تلقائياً عند وصول رسالة جديدة.
- [x] **Task 3:** عند فتح غرفة من داخل فيلم/مسلسل أو قناة مباشرة تُسمّى باسم المستخدم (`غرفة <الاسم>`) مع تمرير `userHandle` الحقيقي بدلاً من اسم الفيلم/القناة.
- [x] **Task 4:** إصلاح واجهة الأصدقاء (`FriendsBottomSheet`) لتفتح بكامل ارتفاعها (`84%`، `STATE_EXPANDED` + `skipCollapsed = true`) من المرة الأولى بدلاً من نصف الشاشة.
- [x] **Task 5:** قفل واجهة المشاهدة الجماعية للزوار (Guest) مع شاشة قفل زجاجية أنيقة وزر «تسجيل الدخول / إنشاء حساب» وحماية كل نقاط الدخول (التبويب، الروابط المباشرة، الأفلام، والقنوات).
- [x] **Task 6:** توسيع وتحسين واجهة تسجيل الخروج (`Logout Sheet`) وجميع نوافذ الإعدادات السفلية بعرض الشاشة الكامل وتصميم متوازن ومترجم (AR/FR/EN).
- [x] **Task 7:** إعادة تصميم شاشة استعادة كلمة السر (`showForgotPasswordBottomSheet`) وإصلاح ثغرة كشف كلمة السر الفادحة نهائياً، مع تدفق آمن من خطوتين (إرسال رمز تحقق من 6 أرقام + رابط إلى البريد عبر `/auth/forgot-password` و`/auth/reset-password` في Worker مع صلاحية 10 دقائق وحد محاولات).
- [ ] **Task 8:** استبدال منتقي حساب Google القديم (`AccountPicker`) بـ **Android Credential Manager** الحديث (Sign in with Google bottom sheet) لتسجيل الدخول وإنشاء الحساب مع `GOOGLE_WEB_CLIENT_ID` ومعالجة كل الحالات.
- [ ] **Task 9:** رفع الإصدار إلى `v2.7.0` (`versionCode = 17`)، بناء الـ APK، رفعه على GitHub (`apk-releases` + Release)، وتوثيق إعدادات Google Cloud / Firebase المطلوبة.

## Next Step
البدء بـ **Task 8**: استبدال `AccountPicker` / `AccountManager` بـ **Android Credential Manager** + `googleid` (`GetSignInWithGoogleOption` / `GetGoogleIdOption`) في تسجيل الدخول وإنشاء الحساب مع `GOOGLE_WEB_CLIENT_ID`.
