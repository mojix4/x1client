<p align="center"><img src="art/icon-512.png" width="120" alt="X1"></p>

# X1

Android client (and, in [`windows/`](windows/README.md), Windows client) for [XRay One](https://github.com/sahandfarshad/xray-one): turns on its unblocker DNS on the phone, and runs WireGuard for gaming.

اپ اندروید برای XRay One: DNS تحریم‌شکن را روی گوشی روشن می‌کند و برای بازی وایرگارد دارد.

## تب DNS

- برای هر ساب یک ریبون: با + لینک ساب را بدهید. نام اختیاری است؛ خالی بماند یک اسم بامزه می‌گیرد.
- ریبون بدون لینک برای کانفیگ‌های دستی است (vless، vmess، trojan، ss، hy2).
- روی یک کانفیگ بزنید و دکمه‌ی وسط را روشن کنید: آدرس سرور همان کانفیگ DNS گوشی می‌شود و با کلید ساب (یا رمز خود کانفیگ) فعال می‌شود. فقط DNS از تونل می‌گذرد؛ بقیه‌ی ترافیک دست‌نخورده است.
- با عوض شدن شبکه و پیش از تمام شدن مهلت، خودش دوباره فعال می‌کند.
- اگر UDP 53 در شبکه بسته باشد خودش به TCP می‌رود (یا دستی «DNS با TCP» را روشن کنید).
- «تست اتصال»: رسیدن به ورودی، فعال‌سازی، DNS ورودی، Private DNS، DNS گوشی و مسیر وب. دکمه‌ی تست مرورگر `http://check.xray-one/` را باز می‌کند.

### Private DNS

اگر Private DNS گوشی روی یک هاست باشد DNS را دور می‌زند. یک بار با adb اجازه بدهید تا X1 خودش موقع روشن شدن خاموشش کند و بعد برگرداند:

```
adb shell pm grant app.xo.client android.permission.WRITE_SECURE_SETTINGS
```

### مرورگر

کروم و فایرفاکس اگر «Secure DNS / DNS over HTTPS» روشن باشد از DNS گوشی استفاده نمی‌کنند. اندروید اجازه نمی‌دهد اپ این را عوض کند؛ تست مرورگر نشان می‌دهد لازم است یا نه.

## تب VPN

VPN کامل با موتور Xray (کتابخانه‌ی [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite)، همان موتور v2rayNG). ساب‌ها و کانفیگ‌ها با تب DNS مشترک‌اند: هر سابی که در یکی اضافه شود در دیگری هم هست.

- vless، vmess، trojan، ss و hysteria2؛ ترنسپورت tcp/raw، ws، grpc، httpupgrade، xhttp و kcp؛ tls و reality (sni، fp، pbk، sid، spx، alpn، flow). TUIC و ss با پلاگین پشتیبانی نمی‌شوند.
- یک کانفیگ را انتخاب و دکمه‌ی وسط را روشن کنید. پینگ زنده از داخل خود Xray گرفته می‌شود و آی‌پی و کشور خروجی هم نشان داده می‌شود.
- هر بار فقط یکی از DNS، VPN و WireGuard روشن است؛ روشن کردن یکی بقیه را خاموش می‌کند.

### تنظیمات (چرخ‌دنده بالای صفحه)

- «سایت‌های ایرانی بدون VPN» (پیش‌فرض روشن): از 0.4.3 فقط بر اساس **آی‌پی مقصد** است: هر چه سرورش در ایران است (`geoip:ir`) و شبکه‌ی داخلی مستقیم می‌رود و بقیه از VPN. پسوند `.ir` دیگر ملاک مسیر نیست، پس سایت .ir که پشت Cloudflare یا روی سرور خارج (و فیلتر) است از VPN باز می‌شود. خاموش باشد همه چیز جز شبکه‌ی داخلی از VPN می‌رود. عوض کردنش وقتی وصل هستید VPN را دوباره وصل می‌کند.
- DNS: دامنه‌های `.ir` و `geosite:category-ir` مستقیم از DNS شبکه‌ی خود گوشی (اگر نبود DNS مخابرات) پرسیده می‌شوند تا آی‌پی همانی باشد که ایران می‌بیند؛ جواب فیلترینگ (`10.10.34.x`) دور ریخته و از داخل تونل دوباره پرسیده می‌شود. بقیه‌ی دامنه‌ها فقط از داخل تونل (1.1.1.1 و 8.8.8.8) پرسیده می‌شوند.
- «استثناها»: دو فهرست «همیشه از VPN» و «همیشه مستقیم»، هر خط یک دامنه (با زیردامنه‌ها) یا آی‌پی/CIDR. «همیشه از VPN» بر همه چیز مقدم است.

## تب WireGuard

فایل `.conf` یا لینک `wireguard://` که پنل می‌سازد را اضافه کنید، یا «از ساب‌های تب DNS» تا فایل‌های وایرگارد آن ساب خودکار بیاید. موتورش همان wireguard-go رسمی است. روشن کردن وایرگارد DNS را خاموش می‌کند و برعکس.

## پنل

نیاز به XRay One نسخه‌ی 0.21.1 یا بالاتر (هدر `XO-Unblock`، کلید کانفیگ دستی و اسم تست `check.xray-one`).

## ساخت

`app/libs/libv2ray.aar` (حدود ۶۲ مگابایت) در git نیست؛ پیش از ساخت یک بار `bash scripts/get-libv2ray.sh` را بزنید (نسخه‌ی v26.12.2، با sha256). GitHub Actions همین کار را خودش می‌کند. فایل‌های geoip.dat و geosite.dat داخل همین aar هستند.

هر push روی `main` در GitHub Actions یک APK می‌سازد (Actions › آخرین اجرا › Artifacts). تگ `v*` آن را در Releases هم می‌گذارد.

برای اینکه نسخه‌های بعدی روی قبلی نصب شوند یک کلید ثابت بسازید و در Settings › Secrets › Actions بگذارید:

```
keytool -genkeypair -v -keystore xo.jks -alias xo -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 xo.jks   # -> XO_KEYSTORE_B64
```

و `XO_KEYSTORE_PASSWORD`، `XO_KEY_ALIAS` (`xo`) و `XO_KEY_PASSWORD`. بدون آن‌ها APK با کلید موقت امضا می‌شود و برای نصب نسخه‌ی تازه باید قبلی را پاک کنید.

Local: `gradle assembleRelease` (JDK 17, Android SDK 35).

## License

MIT

## ویندوز

نسخه‌ی ویندوز در پوشه‌ی [`windows/`](windows/README.md) است (Compose Desktop، ساخت جدا از اپ اندروید). GitHub Actions با تگ `win-v*` فایل MSI و نسخه‌ی پرتابل را می‌سازد.
