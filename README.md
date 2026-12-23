# Prime OTT

تطبيق أندرويد (Kotlin) للبث المباشر (IPTV)، الأفلام والمسلسلات (TMDB)، والمشاهدة الجماعية (Watch Together) مع دردشة صوتية، وخادم خلفي على Cloudflare Workers.

## هيكلة المشروع

```
app/src/main/java/com/primeott/app/
├── core/            AppConfig: روابط السيرفر ومفاتيح API (من BuildConfig)
├── data/
│   ├── remote/      SessionManager: الجلسة، المفضلة، سجل المشاهدة
│   └── repository/  OttRepository (TMDB + Panel API)، PrimeVodExtractor (السيرفرات)
├── domain/model/    نماذج البيانات (VodItem, Channel, WatchRoom, ...)
└── presentation/
    ├── auth/        تسجيل الدخول، التسجيل، إعدادات البروفايل
    ├── onboarding/  SplashActivity
    ├── sections/    Home / Movies / Series
    ├── livetv/      القنوات المباشرة
    ├── detail/      صفحة الفيلم/المسلسل + المشغل المدمج
    ├── player/      محركات ExoPlayer (VOD و Live)
    ├── watch/       غرف المشاهدة الجماعية + الصوت (WatchRoomsFragment)
    ├── profile/     ProfileFragment (تبويب البروفايل)
    ├── ads/         نافذة الإعلان
    └── common/      أدوات مشتركة
cloudflare_worker.js + wrangler.toml   خادم Cloudflare
```

## البناء

المتطلبات: JDK 17+ و Android SDK 34.

```bash
cp secrets.properties.example secrets.properties   # اختياري
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew assembleDebug      # app/build/outputs/apk/debug/
./gradlew assembleRelease    # app/build/outputs/apk/release/
```

> ⚠️ `cloudflare_worker.js` في هذا المستودع لا يحتوي على كل المسارات التي يستعملها التطبيق
> (`/api/app/config`, `/api/v2/catalog`, `/api/watch/*` ...). لا تنشره فوق الـ Worker الحالي قبل مزامنته مع النسخة المنشورة.
