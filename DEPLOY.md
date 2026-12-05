# Deployment & Environment Setup Guide

Этот документ описывает подготовку облачного окружения (Google Cloud OAuth 2.0 и Dokploy) для запуска **Personal Planner Agent**.

---

## 1. Настройка Google Cloud OAuth 2.0

1. Откройте [Google Cloud Console](https://google.com) и создайте новый проект (например, `personal-planner-agent`).
2. Перейдите в **APIs & Services → Library** и включите два API:
   * **Google Calendar API**
   * **Google Tasks API**
3. Перейдите в **APIs & Services → OAuth consent screen**:
   * Выберите тип **External**, укажите название приложения и ваш email.
   * В разделе **Scopes** добавьте два разрешения:
     * `https://www.googleapis.com/auth/calendar`
     * `https://www.googleapis.com/auth/tasks`
   * В разделе **Test users** добавьте свой Google-аккаунт (пока приложение в статусе *Testing*, вход разрешён только пользователям из этого списка; проходить публичную верификацию для личного использования не требуется).
4. Перейдите в **APIs & Services → Credentials → Create Credentials → OAuth client ID**:
   * Application type: **Web application**.
   * **Authorized redirect URIs**:
     * `http://localhost:3000/api/auth/google/callback` (для локальной разработки)
     * `https://<ваш-домен>/api/auth/google/callback` (для продакшена в Dokploy)
   * Сохраните полученные `Client ID` и `Client Secret`.

---

## 2. Генерация секрета приложения

Сгенерируйте случайный 48-символьный ключ для переменной `APP_AUTH_SECRET`:

```bash
openssl rand -hex 24
```

---

## 3. Деплой в Dokploy

1. В панели **Dokploy** создайте новый сервис типа **Application**.
2. Подключите GitHub-репозиторий `personal-planner-agent`:
   * Branch: `main`
   * Build Type: **Dockerfile**
3. Перейдите во вкладку **Domains**:
   * Добавьте ваш домен (например, `planner.yourdomain.ru`).
   * Container Port: `3000`.
   * Включите **HTTPS** (Let's Encrypt).
4. Перейдите во вкладку **Mounts (Volumes)** и создайте постоянный том (чтобы база SQLite и OAuth-токены сохранялись при редеплоях):
   * Type: `Volume Mount`
   * Volume Name: `planner-data`
   * Mount Path: `/data`
5. Перейдите во вкладку **Environment**, скопируйте содержимое `.env.example` и заполните реальные значения:
   * `APP_BASE_URL` — ваш HTTPS-домен без слэша на конце.
   * `APP_AUTH_SECRET` — сгенерированный пароль из шага 2.
   * `TIMEWEB_AI_BASE_URL` и `TIMEWEB_AI_API_KEY` — из панели Timeweb Cloud (раздел AI Gateway / AI-агенты).
   * `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `GOOGLE_REDIRECT_URI` — из шага 1.
6. Нажмите **Deploy**.

---

## 4. Первичная авторизация после запуска

1. Откройте `https://<ваш-домен>` в браузере и войдите по паролю `APP_AUTH_SECRET`.
2. Перейдите во вкладку **Настройки → Подключить Google** и завершите OAuth-авторизацию (подтвердив доступ на экране предупреждения *Google hasn't verified this app → Continue*).
3. На мобильном устройстве (iOS Safari / Android Chrome) выберите **«На экран Домой» (Add to Home Screen)** для установки PWA.
