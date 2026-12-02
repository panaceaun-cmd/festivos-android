# Передача проекта «Súper Calendario Español» в новый чат

## Первое сообщение для нового чата (скопируйте целиком)
Продолжаем проект «Súper Calendario Español» (репозиторий panaceaun-cmd/festivos-android, приватный). Это один самодостаточный index.html, который используют Android (WebView), iPhone (WKWebView) и Windows (Tauri). Я прикладываю актуальный festivos-android.zip и этот файл. Сначала распакуй архив, прочитай файл HANDOFF_новый_чат.md и работай по правилам из него.

## Правила работы (обязательные)
1. Отвечать по-русски, комментарии в коде писать по-английски.
2. Каждую правку проверять в Playwright; что проверить не удалось (Kotlin не компилируется, Android/Windows на устройстве) — говорить прямо.
3. Менять ТОЛЬКО то, что просят.
4. Новые тексты интерфейса — сразу на все 50 языков (переводы делать субагентами).
5. После каждой правки сразу присылать обновлённые файлы и архив проекта festivos-android.zip.
6. В каждом ответе присылать ВСЕ файлы, которые нужно заменить на GitHub (никаких «из прошлого сообщения» и «есть в архиве»).
7. Для GitHub давать только прямые кликабельные ссылки (ветка main, не проверены), без путей со стрелками:
   - index.html: https://github.com/panaceaun-cmd/festivos-android/upload/main/app/src/main/assets
   - Kotlin: https://github.com/panaceaun-cmd/festivos-android/upload/main/app/src/main/java/com/festivosespana/app
   - манифест: https://github.com/panaceaun-cmd/festivos-android/upload/main/app/src/main
   - workflows: https://github.com/panaceaun-cmd/festivos-android/upload/main/.github/workflows
8. В самом конце каждого ответа, под файлами, писать дату и время написания ответа (Мадрид).

## Устройство проекта
- Страница: app/src/main/assets/index.html (копия лежит в корне архива как index.html). Последняя версия = s177.
- Android: app/src/main/java/com/festivosespana/app/ — MainActivity.kt (мост AndroidBridge), NotificationScheduler.kt, ReminderReceiver.kt, NotifActionReceiver.kt, HolidayWidget.kt, InstallResultReceiver.kt и др.
- Windows: Tauri, workflow build-windows.yml. Android: build-aab.yml (qa-APK и AAB для Google Play), tests.yml (20 проверок, tests/run_tests.py).
- Переводы: таблица I18N на 50 языков внутри index.html + дополнения вида X_TR; файлы для носителей — translations-review/*.csv.
- Версия приложения: 1.<номер сборки GitHub>.

## Что сделано в последних правках
- Фон по умолчанию (пляж, светлость 80%), тёмная тема с автозатемнением, подложки под текстом и заголовками, подложка вокруг каждого месяца в «Год».
- Предупреждение «Это прошедшее время»; повтор «Ещё один раз» (цепочка), повтор «каждые N дней».
- Шаблоны напоминаний, возраст именинника, заметки к данным, резервная копия, диагностика, виджет, «Мосты и рабочие дни» внутри «Планирование».
- «Отложить 10 мин» и «Готово» в уведомлении на 50 языках.
- Кнопка «🔄 Обновить приложение» (Android: проверка + автопроверка при запуске + PackageInstaller; Windows: скачивание Setup.exe; браузер: перезагрузка).
- Кнопка «➕ Добавить дополнительное время срабатывания» (напоминания, разделы праздников, один праздник, планирование; до 12 доп. времён).

## Открытые вопросы
1. Автообновление НЕ заработает, пока репозиторий приватный. Нужно одно из двух: сделать festivos-android публичным (https://github.com/panaceaun-cmd/festivos-android/settings) ИЛИ создать публичный репозиторий festivos-updates + токен в секрете UPDATES_TOKEN (https://github.com/panaceaun-cmd/festivos-android/settings/secrets/actions/new). Текст ошибки «Открываю страницу загрузки» устарел — ссылка больше не открывается; нужен новый текст на 50 языков.
2. Kotlin (PackageInstaller, виджет, диагностика, резервная копия, «Отложить») не компилировался и не проверялся на телефоне. Результат последней сборки Android неизвестен — нужно посмотреть вкладку Actions: https://github.com/panaceaun-cmd/festivos-android/actions
3. Установка без вопроса возможна только на Android 12+ и если приложение уже ставилось этим способом; иначе система один раз просит подтвердить. Windows-программа сама себя обновить не может.
4. Дополнительные времена напоминаний не входят в резервную копию.
5. Автоперевод не проверен носителями языков.
6. Местные праздники 2027 для части городов не опубликованы; Rust-код сохранения окна Windows не компилировался.
