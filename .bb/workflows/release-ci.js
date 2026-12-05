export const meta = {
  name: "release-ci",
  description: "После push в main дожимает GitHub Actions до зелёного deploy",
  phases: [
    { title: "Watch", detail: "Проверить последний прогон deploy.yml" },
    { title: "Fix", detail: "Починить падение и сделать обычный push" },
  ],
};

const rules = [
  "Репозиторий: personal-planner-agent, ветка main, origin git@github.com:alexander-mart/personal-planner-agent.git.",
  "Работай в текущем checkout. Не делай git push --force, git reset --hard, git clean и не удаляй кеши Docker на этой машине.",
  "Не коммить секреты, .env, timeweb-models-price.json, timeweb-models-price-api-v3.json и прочие неотслеживаемые файлы, которые ты не менял.",
  "На диске около 380 МБ свободно. Не запускай docker build и docker system prune.",
  "Ответ начинается ровно с одной строки STATUS: success, STATUS: failure или STATUS: missing. Дальше короткий отчёт.",
].join("\n");

const watchPrompt = [
  "Ты следишь за сборкой после push в main. Ничего не коммить и не пушь.",
  rules,
  "Подожди 8 секунд, затем посмотри последний прогон workflow .github/workflows/deploy.yml.",
  "Команда: gh run list --workflow deploy.yml --branch main --limit 1. Если прогон ещё идёт, дождись его через gh run watch <id> --exit-status.",
  "Если файла deploy.yml ещё нет на origin/main, опроси origin раз в 20 секунд не дольше 30 минут. Сборку в соседнем worktree не перебивай и ничего не правь, пока workflow не появится.",
  "Если за 30 минут workflow так и не появился, первая строка ответа: STATUS: missing.",
  "Если последний прогон завершился успехом: STATUS: success и укажи id прогона.",
  "Если прогон упал: STATUS: failure, id прогона и краткая причина из gh run view <id> --log-failed. Код не меняй.",
].join("\n");

function fixPrompt(report) {
  return [
    "Сборка deploy.yml на main упала. Почини причину и сделай обычный git push в main.",
    rules,
    "Смотри только лог упавшего прогона (gh run view --log-failed). Правь Dockerfile, .github/workflows/deploy.yml или код, из-за которого падает именно эта сборка.",
    "Не трогай чужие незакоммиченные правки. Перед коммитом git pull --ff-only origin main. Если fast-forward невозможен, остановись и верни STATUS: failure, не делай rebase с переписыванием истории и не делай force push.",
    "После обычного git push не жди новый прогон сам: это сделает следующий Watch.",
    "Если починить нельзя без секрета или решения человека, ничего не пушь и напиши, чего не хватает.",
    "Первая строка: STATUS: failure, если push не сделан, или STATUS: success, если push прошёл.",
    "",
    "Отчёт Watch:",
    report,
  ].join("\n");
}

const reports = [];
let status = "missing";
for (let attempt = 1; attempt <= 4; attempt++) {
  log("watch " + attempt + " из 4");
  const watched = await agent(watchPrompt, {
    provider: "acp-grok",
    model: "composer-2.5",
    reasoningLevel: "medium",
    phase: "Watch",
    label: "watch-" + attempt,
  });
  const watchText = typeof watched === "string" ? watched : "";
  reports.push(watchText);
  if (watchText.indexOf("STATUS: success") !== -1) {
    status = "success";
    break;
  }
  if (watchText.indexOf("STATUS: missing") !== -1) {
    status = "missing";
    log("deploy.yml на origin/main ещё нет, правки не запускаю");
    break;
  }
  log("fix " + attempt + " из 4");
  const fixed = await agent(fixPrompt(watchText), {
    provider: "acp-grok",
    model: "composer-2.5",
    reasoningLevel: "medium",
    phase: "Fix",
    label: "fix-" + attempt,
  });
  reports.push(typeof fixed === "string" ? fixed : "");
  status = "pushed";
}
if (status !== "success") {
  log("лимит 4 круга, оставшиеся падения не смотрел");
}
return { status: status, reports: reports };
