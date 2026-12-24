# AI Node LLM Server (Android Native + Mesa Turnip Vulkan 1.3)

Лёгкий нативный Android APK для запуска **`llama-server`** на **DJI RM510B (Snapdragon 865 / Adreno 650, Android 10)** и других Android AI-нодах **без Termux и без root**.

## Возможности
- **GPU на Adreno 650 поверх Android 10:** встроенный **Khronos Vulkan Loader (`libvkloader.so`)** + драйвер **Mesa Turnip (`libvulkan_freedreno.so`)** обходят старый системный Vulkan 1.1 прошивки DJI и дают `llama-server` полноценный Vulkan 1.3 (`-ngl 99`). Если Turnip не стартует — автоматический откат на быстрый нативный CPU (`armv8.2-a+dotprod+fp16`).
- **USB MTP + выбор `.gguf` из памяти пульта:** при запуске создаёт видимую по MTP папку `/sdcard/AINodeModels`, умеет автоматически сканировать всю память и microSD на `.gguf`-файлы, а также выбирать файл через стандартный Проводник.
- **OpenAI API (`:8080/v1/chat/completions`)** для `cybergirl-hub` и `olx-ai-hunter`.
- **Встроенная телеметрия (`:8790/metrics`)** для Battery Guard 40–80% в `cybergirl-hub v53.236` + **Ночной экран (Anti-Sleep)** + WakeLock/WifiLock + автозапуск.

## Как собрать APK на GitHub Actions
1. Залей содержимое архива в новый (можно приватный) репозиторий на GitHub.
2. Перейди во вкладку **Actions** → **Build AI Node LLM Server APK (Turnip Vulkan)** → нажми **Run workflow**.
3. Через ~6–8 минут скачай готовый подписанный **`ai-node-llm-server-arm64.apk`** из раздела **Artifacts**.
4. Установи на пульт, скопируй `.gguf` модель в `/sdcard/AINodeModels` по USB MTP (или в `Download`), выбери модель в интерфейсе и нажми **🧪 Проверить GPU** → **▶ Запустить LLM**.
