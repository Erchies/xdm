# Como atualizar este fork

Este fork (`Erchies/xdm`) junta quatro projetos:

| O que | Repositório de base | Onde está aqui |
|---|---|---|
| O XDM em si | [subhra74/xdm](https://github.com/subhra74/xdm) | tudo em `app/` |
| Listagem do GoFile | [ltsdw/gofile-downloader](https://github.com/ltsdw/gofile-downloader), via o projeto local `Documents\gofile-downloader-gui` | `app/XDM/XDM.Core/FileHosts/GofileResolver.cs` |
| Listagem do Bunkr | [ZeroHackz/BunkrDownloader-Portable](https://github.com/ZeroHackz/BunkrDownloader-Portable), que segue [Lysagxra/BunkrDownloader](https://github.com/Lysagxra/BunkrDownloader) | `app/XDM/XDM.Core/FileHosts/BunkrResolver.cs` e `BunkrHtml.cs` |
| Listagem do Erome | [M4p4/EromeDownloader](https://github.com/M4p4/EromeDownloader) | `app/XDM/XDM.Core/FileHosts/EromeResolver.cs` |

A leitura de HTML que o Bunkr e o Erome usam fica em `FileHosts/SimpleHtml.cs`.

O XDM **não** se atualiza mais com `git merge` (veja o passo 3). GoFile, Bunkr e Erome são em Python e foram **reescritos em C#**, então não dá para dar merge neles: você vê o que mudou lá e aplica a mesma mudança no arquivo C# correspondente. As tabelas abaixo dizem onde.

Os comandos usam `git`, `gh` (GitHub CLI) e `dotnet` (SDK 8). Rode no **Git Bash**, a partir da pasta do fork.

Para levar uma mudança ao outro PC não é preciso recompilar lá: o push publica uma release
e o próprio XDM se atualiza pelo botão **Procurar atualizações** (veja o passo 7).

---

## 1. Linha de base

Versões de cada base usadas como referência. **Atualize esta tabela sempre que portar algo** (passo 6).

| Base | Branch | Commit de referência | Data do commit |
|---|---|---|---|
| subhra74/xdm | `master` | `1ca5a25aae007826c859c81bea494e7c102e1242` | 2023-06-19 |
| ZeroHackz/BunkrDownloader-Portable | `release/latest` | `55ef66e` (nada novo de descoberta de links) | 2026-12-20 |
| Lysagxra/BunkrDownloader | `main` | `8c50d81` (nada novo a portar, veja as pendências) | 2026-12-20 |
| ltsdw/gofile-downloader | `main` | `48349ba` (não portado: só linha de comando e pastas) | 2026-09-30 |
| M4p4/EromeDownloader | `main` | `a3ee9d3a4cf6415cc967c3690fc0335adf4f3d1b` | 2026-06-01 |
| gofile-downloader-gui (local) | — | sem git | — |

Referências conferidas em 2026-12-23.

---

## 2. Ver se alguma base mudou

Um comando mostra, para cada base, os commits novos desde a linha de base e os arquivos alterados:

```bash
while read repo base branch; do
  echo "== $repo ($branch)"
  gh api "repos/$repo/compare/$base...$branch" --jq '"commits novos: \(.ahead_by)", (.commits[] | "  " + .sha[0:7] + " " + (.commit.message | split("\n")[0])), (.files[] | "  arquivo: " + .filename)'
done <<'EOF'
subhra74/xdm 1ca5a25aae007826c859c81bea494e7c102e1242 master
ZeroHackz/BunkrDownloader-Portable 55ef66e release/latest
Lysagxra/BunkrDownloader 8c50d81 main
ltsdw/gofile-downloader 48349ba main
M4p4/EromeDownloader a3ee9d3a4cf6415cc967c3690fc0335adf4f3d1b main
EOF
```

Se tudo mostrar `commits novos: 0`, não há nada a fazer. Para ver o diff completo de um arquivo específico:

```bash
gh api repos/ltsdw/gofile-downloader/compare/640b8a41560808208cfdcf74b135107b8956b625...main --jq '.files[] | select(.filename=="gofile-downloader.py") | .patch'
```

Troque o repositório, o commit, o branch e o nome do arquivo conforme a base.

---

## 3. Atualizar o XDM

> **O XDM original deixou de ser este programa.** Em 07/10/2026 o autor reescreveu o
> projeto em **Kotlin/JVM com interface Swing** (commit `753767a`), e desde então todo o
> desenvolvimento acontece lá. O código C# em que este fork se baseia não recebe mais
> correções. Um `git merge upstream/master` **apagaria o aplicativo C# inteiro** e deixaria
> o fork sem a integração de GoFile, Bunkr e Erome.
>
> Enquanto você quiser continuar com a versão C#, **não dê merge do upstream**. Para
> aproveitar o XDM novo, as listagens precisariam ser reescritas em Kotlin — é um projeto à
> parte, não uma atualização.
>
> O restante desta seção só vale se um dia você decidir voltar a acompanhar o upstream.

### Merge (só se o upstream voltar a ser C#)

O remoto `upstream` aponta para `subhra74/xdm` e `origin` para o seu fork. Se um clone novo não tiver o `upstream`:

```bash
git remote add upstream https://github.com/subhra74/xdm.git
```

Traga as mudanças para o branch onde está a integração (`master`, se o `feature/gofile-bunkr` já foi mesclado nele):

```bash
git fetch upstream
git checkout master
git merge upstream/master
```

Não use `gh repo sync --force` nem o botão "Discard commits" do GitHub: eles apagam a integração.

### Onde podem aparecer conflitos

Os arquivos novos (`FileHosts/`, `FileHostDownloadUIController.cs`, `IFileHostDownloadView.cs`, `Dialogs/FileHostDownload/`, `XDM.FileHosts.Tests/`, `DownloadStats.cs`, `DuplicateDownloads.cs`, `LinkDownloads.cs`, `MainWindow/AllDownloadsRow.cs`, `FileHosts/FileHostRetry.cs`, `FileHosts/HostSlots.cs`, `FileHostRetryService.cs`) não existem no original e não entram em conflito. Estes arquivos do XDM original foram editados e podem conflitar:

| Arquivo | O que a integração acrescentou |
|---|---|
| `app/XDM/XDM.Core/Config.cs` | propriedades `FileHostCreateSubfolders`, `GofileAccountToken`, `GofileWebsiteTokenSalt`, `FileHostIncludeFilter`, `FileHostIgnoreFilter`, `BunkrCleanName`, `QuietLinkDownloads`, `SkipDuplicateDownloads` |
| `app/XDM/XDM.Core/IO/ConfigIO.cs` | leitura e gravação dessas propriedades (os dois lados precisam continuar batendo) |
| `app/XDM/XDM.Core/ApplicationCore.cs` | `using XDM.Core.FileHosts`; em `DownloadFinished`, `FileHostFileDates.Apply` (data de envio do Bunkr) e `LinkDownloads.UnmarkQuiet`; em `GetStateFiles`, os arquivos `<id>.filedate` e `<id>.quiet`; parâmetro `quiet` de `StartDownload` (fila, `ResumeDownload`, `RestartDownload`); `DownloadStats.Update`/`Remove` nos eventos de progresso, fim, falha e cancelamento; checagem de duplicado em `AddDownload`; `FileHostRetryService.TryScheduleRetry` em `DownloadFailed`, `Forget` em `DownloadFinished` e `Transfer` em `RestartDownload`; `<id>.filehost` em `GetStateFiles`; `FileHostRetryService.Slots` (um download do Bunkr por vez) em `StartDownload`, `ResumeDownload`, `ProcessNextQueuedItem` e nos eventos de fim, falha e cancelamento; parâmetro `fileHost` de `StartDownload` |
| `app/XDM/XDM.Core/IApplicationCore.cs` | parâmetro opcional `quiet` em `StartDownload` |
| `app/XDM/XDM.Core/IPlatformUIService.cs` | método `ShowFileHostDownloadWindow` |
| `app/XDM/XDM.Core/UI/NewDownloadDialogUIController.cs` | desvio de links GoFile/Bunkr/Erome para a janela nova; checagem de duplicado e `quiet` em `OnDownloadClicked` |
| `app/XDM/XDM.Core/UI/DownloadSelectionUIController.cs` e `VideoDownloaderUIController.cs` | checagem de duplicado (só na lista) e `quiet` em `StartDownload` |
| `app/XDM/XDM.Core/XDM.Core.projitems` | lista dos arquivos novos |
| `app/XDM/XDM.Wpf.UI/MainWindow/MainWindow.xaml` e `.xaml.cs` | item de menu `menuFileHostDownload` (índice 3 do menu Novo); aba "Todos" (`lvAll`, índice 0 da lista de categorias, o que desloca Em andamento para 1 e Concluídos para 2); colunas de velocidade e tempo restante; `TxtStats` no rodapé; item `menuSkippedDownloads` |
| `app/XDM/XDM.Wpf.UI/MainWindow/InProgressDownloadEntryWrapper.cs` | propriedades `StateText`, `SpeedText`, `EtaText`, `SpeedValue` e `OnStatusChanged` |
| `app/XDM/XDM.Wpf.UI/Dialogs/Settings/GeneralSettingsView.xaml` e `.xaml.cs` | caixas `ChkQuietLinkDownloads` e `ChkSkipDuplicates` (junto de `ChkOverwrite`) |
| `app/XDM/XDM.Wpf.UI/MainWindow/WpfPlatformUIService.cs` | abre a janela nova |
| `app/XDM/XDM.Gtk.UI/GtkPlatformUIService.cs` | aviso de "não disponível" no Linux |
| `app/XDM/XDM.Wpf.UI/XDM.Wpf.UI.csproj` | compila e copia o `xdm-guide.exe` (integração com navegadores) |
| `app/XDM/Lang/English.txt` e `Portuguese Brazil.txt` | chaves `MENU_FILEHOST_DOWNLOAD`, `FH_*`, `SKIP_*`, `SETTINGS_QUIET_LINKS`, `SETTINGS_SKIP_DUPLICATES`, `MENU_SKIPPED_DOWNLOADS`, `MSG_NO_SKIPPED_DOWNLOADS`, `ALL_DOWNLOADS`, `COL_SPEED` e `SB_*` no fim do arquivo |

Ao resolver um conflito, mantenha os dois lados: o que veio do original e o que a integração acrescentou. Se o original **adicionar um método** a `IPlatformUIService`, a compilação acusa em `WpfPlatformUIService` e `GtkPlatformUIService` até você implementar nos dois.

Depois do merge, siga o passo 6.

---

## 4. Portar uma mudança do GoFile

A base é o `gofile-downloader.py` do ltsdw, mais as correções do seu `gofile-downloader-gui` (`src/gofile_core.py`). Tudo fica em `GofileResolver.cs`.

### Correção rápida sem recompilar

A mudança mais comum do GoFile é trocar o **salt** do `X-Website-Token`. Os sintomas no log da janela são "não foi possível criar uma conta de visitante" ou "o GoFile recusou a listagem". No script do ltsdw, o salt é a última parte da string em `generate_website_token` (procure por `::en-US::`). Cole o valor novo em **Novo → Download do GoFile / Bunkr → Opções → Salt do X-Website-Token**. O valor fica salvo nas configurações. Depois vale atualizar o padrão no código também.

### Onde cada coisa está

| No Python | No C# (`GofileResolver.cs`) |
|---|---|
| salt (`12af056dacea0b`) | `DefaultWebsiteTokenSalt` |
| janela de 4 h (`14400`) | `TokenSlotSeconds` |
| `generate_website_token` (`UA::en-US::token::slot::salt`, sha256) | `GenerateWebsiteToken` |
| `https://api.gofile.io` | `ApiBase` |
| `POST /accounts` (conta de visitante) | `Authenticate` |
| `GET /contents/{id}?cache=true&sortField=createTime&sortDirection=1&password=sha256` | `FetchContent` |
| status `error-passwordRequired`, `error-passwordWrong`, `error-notFound` | `switch` em `FetchContent` |
| headers da API (`X-Website-Token`, `X-BL`, `Authorization`, `Cookie`) | `ApiHeaders` |
| headers do download do arquivo | `DownloadHeaders` (mais `Cookies = "accountToken=..."` em `AddFile`) |
| percorrer pastas e `children` | `Walk` e `AddFile` |
| user agent padrão (`Mozilla/5.0`) | `DefaultUserAgent` |
| links `gofile.io/d/...` e `gofile.io/w/...` | `LinkRegex` |
| `sanitize_name`, nomes repetidos | `FileHostNames.Sanitize`, `FileHostNameRegistry` (`FileHostNames.cs`) |

### Testes que dependem desses valores

`app/XDM/XDM.FileHosts.Tests/GofileResolverTests.cs` compara o token e o hash da senha com valores calculados em Python. Se a fórmula ou o salt mudar, recalcule e troque os valores esperados:

```bash
py -c "from hashlib import sha256; print(sha256(b'Mozilla/5.0::en-US::abc::123456::NOVO_SALT').hexdigest())"
```

### Sobre o projeto local

`Documents\gofile-downloader-gui` não está no git, então não dá para comparar versões dele. Se você corrigir algo lá, anote o que mudou e aplique no `GofileResolver.cs`. Vale criar um repositório para ele (`git init`) para ter esse histórico.

---

## 5. Portar uma mudança do Bunkr

O ZeroHackz/BunkrDownloader-Portable puxa as mudanças do Lysagxra/BunkrDownloader de tempos em tempos. **Verifique os dois**: o Lysagxra costuma ter as correções primeiro. Os caminhos de arquivo são diferentes entre eles.

Só a parte que **descobre os links** foi portada. Download, conexões paralelas, retomada, limite de velocidade e fila são do próprio XDM, então mudanças em `downloaders/`, `managers/`, `rate_limiter`, `dry_run` e checagem de disco podem ser ignoradas. A exceção é `_apply_item_mtime` (em `downloaders/media_downloader.py`), que põe a data de envio como data de modificação do arquivo.

A base portada hoje é o **Lysagxra**, que está à frente do ZeroHackz: Referer novo, regra de nome por prefixo, nome limpo e datas. Quando o ZeroHackz puxar essas mudanças, não há nada a portar delas.

### Onde cada coisa está

| No Python (ZeroHackz → Lysagxra) | No C# |
|---|---|
| `src/config.py` → `BUNKR_API` | `BunkrResolver.SignApi` |
| `src/config.py` → `DOWNLOAD_API` | `BunkrResolver.DownloadApi` |
| `src/config.py` → `DOWNLOAD_REFERER` | `BunkrResolver.DownloadReferer` |
| `src/config.py` → `FALLBACK_DOMAIN` | `BunkrResolver.FallbackDomain` |
| `src/config.py` → `STATUS_PAGE` | `BunkrResolver.StatusPage` |
| `src/config.py` → `HEADERS` (User-Agent) | `BunkrResolver.UserAgent` |
| `src/config.py` → `URL_TYPE_MAPPING` (`a`, `f`, `i`, `v`) | `BunkrResolver.AlbumTypes` / `FileTypes` |
| `src/config.py` → `JS_VARS_REGEX`, `MEDIA_SLUG_REGEX` | `BunkrHtml.JsVarsRegex`, `BunkrHtml.MediaSlugRegex` |
| `src/crawlers/api_utils.py` → `extract_page_vars`, `extract_file_id` | `BunkrHtml.GetPageVariables`, `BunkrHtml.GetFileId` |
| `src/crawlers/api_utils.py` → `unescape_js_path` | `BunkrHtml.UnescapeJsPath` |
| `src/crawlers/api_utils.py` → `get_download_response` | `BunkrResolver.GetUnsignedUrl` |
| `src/crawlers/api_utils.py` → `get_api_response` (assinatura do link) | `BunkrResolver.GetDownloadLink` |
| `src/crawlers/crawler_utils.py` → `extract_item_pages` (classes do `<a>`) | `BunkrHtml.ItemLinkClasses`, `GetItemPages` |
| `src/crawlers/crawler_utils.py` → `extract_next_album_pages` | `BunkrHtml.GetPageCount` |
| `src/crawlers/crawler_utils.py` → `get_item_filename` (classes do `<h1>`, e-mail da Cloudflare) | `BunkrHtml.ItemNameClasses`, `GetItemFileName`, `ReplaceCloudflareEmails` |
| `src/crawlers/crawler_utils.py` → `format_item_filename` → `_format_item_filename` | `BunkrResolver.FormatItemFileName` |
| `src/crawlers/crawler_utils.py` → `get_download_info` (`clean_name`) | `BunkrResolver.ResolveItem`, `FileHostOptions.BunkrCleanName` (caixa "nomes limpos" em Opções) |
| (só Lysagxra) `src/crawlers/date_utils.py` → `extract_item_dates` (classe `theDate`, pareada por posição com os links) | `BunkrHtml.GetItemDates` |
| (só Lysagxra) `src/crawlers/date_utils.py` → `get_item_date` | `BunkrHtml.GetItemDate` |
| (só Lysagxra) `src/crawlers/date_utils.py` → `_parse_date_string`, `_DATE_FORMATS` | `BunkrHtml.ParseDate`, `BunkrHtml.DateFormats` |
| (só Lysagxra) `src/downloaders/media_downloader.py` → `_apply_item_mtime` | `ResolvedFile.LastModified` → `FileHostFileDates` (salvo por `FileHostDownloadUIController.AddDownloads`, aplicado em `ApplicationCore.DownloadFinished`) |
| `src/url_utils.py` → `src/misc/url_utils.py` → `get_album_name` | `BunkrHtml.AlbumNameClasses`, `GetAlbumName` |
| `src/url_utils.py` → `src/misc/url_utils.py` → `check_url_type` / `resolve_url_type` | `BunkrResolver.GetUrlType`, `HostRegex` |
| `src/bunkr_utils.py` → `src/misc/bunkr_utils.py` → classes da página de status | `BunkrHtml.StatusRowClasses`, `GetServerStatus` |
| `src/general_utils.py` → `src/misc/general_utils.py` → `fetch_page` (troca de domínio no 403) | `BunkrResolver.FetchPage` |
| `src/file_utils.py` → `src/misc/file_utils.py` → `matches_ignore_list` / `matches_include_list` | `FileHostOptions.ShouldSkip` (vale para Bunkr e Erome) |

A varredura de HTML em si (achar tags, ler atributos, pegar o texto) está em `SimpleHtml.cs`, compartilhada com o Erome; no `BunkrHtml.cs` ficam só os seletores do Bunkr.

Os testes em `app/XDM/XDM.FileHosts.Tests/BunkrResolverTests.cs` usam HTML de exemplo com as classes atuais. Quando mudar uma classe em `BunkrHtml.cs`, mude também no HTML de exemplo do teste.

---

## 6. Portar uma mudança do Erome

O [M4p4/EromeDownloader](https://github.com/M4p4/EromeDownloader) é um script só, o
`dump.py`. Só a parte que **descobre os links** foi portada (`_collect_album_data`); o
download, as conexões simultâneas e as tentativas são do XDM.

O site é simples e muda pouco, mas tudo depende de três coisas na página do álbum: a meta
tag `og:title`, as tags `<source src>` e as `<div class="img" data-src>`.

### Onde cada coisa está

| No Python (`dump.py`) | No C# (`EromeResolver.cs`) |
|---|---|
| `HOST` (`www.erome.com`) | `HostName`, `HostRegex` |
| `USER_AGENT` | `UserAgent` |
| url de álbum (`/a/<id>`) | `AlbumPathRegex`, `TryParseAlbum` |
| `_collect_album_data` → `og:title` | `GetAlbumTitle` |
| `_collect_album_data` → `soup.find_all("source")` | `GetMediaUrls` (tags `source`) |
| `_collect_album_data` → `div.img[data-src]` | `GetMediaUrls` (`ImageClasses`) |
| `_collect_album_data` → `list({*videos, *images})` | `GetMediaUrls` (sem repetidos, mas na ordem da página) |
| `_clean_album_title` | `FileHostNames.Sanitize` |
| `headers={"Referer": album, ...}` no download | `Headers["Referer"]` de cada `ResolvedFile` |
| `--skip-videos` / `--skip-images` | filtros de nome em Opções (`FileHostOptions.ShouldSkip`) |

O `Referer` é o detalhe que mais importa: o CDN do Erome recusa o arquivo sem ele.

Os testes ficam em `app/XDM/XDM.FileHosts.Tests/EromeResolverTests.cs`, com uma página de
exemplo no mesmo formato da que o projeto usa nos testes dele.

---

## Sintoma → provável causa

| O que aparece no log da janela | Provável causa | Onde mexer |
|---|---|---|
| GoFile: "não foi possível criar uma conta de visitante" ou "recusou a listagem" | salt ou fórmula do token mudou | salt em Opções; `DefaultWebsiteTokenSalt`, `GenerateWebsiteToken` |
| GoFile: "não respondeu com JSON (HTTP 403)" | headers ou Cloudflare | `ApiHeaders` |
| GoFile: lista, mas o download falha no XDM | header ou cookie de download | `DownloadHeaders`, `AddFile` |
| Bunkr: "Nenhum arquivo encontrado no álbum" | classes do link de item mudaram | `BunkrHtml.ItemLinkClasses` |
| Bunkr: só a primeira página do álbum é listada | paginação mudou | `BunkrHtml.GetPageCount` |
| Bunkr: "Não foi possível obter o link de download" | `jsCDN`, `data-file-id` ou API de download mudou | `GetPageVariables`, `GetFileId`, `DownloadApi` |
| Bunkr: lista, mas o download falha com 403 no XDM | `Referer` ou assinatura mudou | `DownloadReferer`, `SignApi` |
| Bunkr: nomes estranhos ou só o código do CDN | classes do `<h1>` mudaram | `BunkrHtml.ItemNameClasses` |
| Bunkr: "Não foi possível carregar ... (HTTP 403)" | domínio alternativo mudou | `FallbackDomain` |
| Bunkr: a data de modificação dos arquivos é a hora do download | a classe `theDate` ou o formato da data mudou | `BunkrHtml.GetItemDates`, `DateFormats` |
| Bunkr: nome de arquivo com \u00e9 no lugar do acento, e download 404 | o site escapou o caminho e a decodificação falhou | `BunkrHtml.UnescapeJsPath` |
| Erome: "Nenhum arquivo encontrado em ..." | as tags `<source>` ou a classe `img` mudaram | `EromeResolver.GetMediaUrls`, `ImageClasses` |
| Erome: lista, mas o download falha com 403 no XDM | o CDN passou a exigir outro `Referer` ou um cookie | `EromeResolver.Resolve` (`pageUrl`) |
| Erome: a pasta sai com o código do álbum em vez do nome | a meta `og:title` mudou | `EromeResolver.GetAlbumTitle` |
| Erome: nenhuma resposta do site | pode ser bloqueio do provedor: teste `curl -I https://www.erome.com/` | nada a mexer no código |
| Um download falha e o XDM não tenta sozinho de novo | sem registro `<id>.filehost`, 5 tentativas gastas na última hora, ou a página não lista mais o arquivo com o mesmo nome | `FileHostRetry`, `FileHostRetryService` (o motivo fica no `log.txt` com `XDM_DEBUG_MODE=1`) |

---

## Pendências conhecidas

Sobre a nova tentativa automática (links que expiram):

- Cada download de GoFile/Bunkr/Erome guarda em `<id>.filehost` a página de onde veio (no Bunkr, a página do
  arquivo; nos outros, o álbum ou pasta) e o link colado. Na falha, o XDM relista essa página, troca o link
  assinado e retoma de onde parou: até 5 tentativas, esperando 5s, 15s, 45s, 2min e 5min.
- **Pasta do GoFile com senha:** a senha não é guardada, então a nova tentativa não consegue relistar e o
  download fica parado. Use "Reiniciar" pela janela do GoFile/Bunkr/Erome, colando o link com a senha.
- **Um download do Bunkr por vez.** O Bunkr só aceita um download por vez, então os arquivos de um álbum entram na
  fila e começam um após o outro, mesmo com o limite geral do XDM em 3. Os segmentos por arquivo (Configurações →
  Rede) continuam valendo, e a **listagem** do álbum ainda abre até 4 páginas ao mesmo tempo
  (`FileHostOptions.MaxParallelRequests`). GoFile e Erome seguem o limite geral.
- O arquivo é reencontrado pelo nome. Se a página passar a dar outro nome a ele (por exemplo ao ligar ou
  desligar "nomes limpos" do Bunkr), a nova tentativa não acha e desiste — só uma página com um único
  arquivo é aceita mesmo com nome diferente.

Conferido em 2026-12-23: nada a portar.

- **Lysagxra/BunkrDownloader:** 10 commits novos. Nenhum muda a descoberta de links:
  o conserto de certificado SSL (`5896782`) usa `certifi` porque o `aiohttp` não acha o
  pacote de certificados em alguns sistemas — no .NET quem fornece isso é o Windows; o
  escape unicode só virou constante de módulo, com o mesmo comportamento que já portamos;
  os guardas de servidor offline são os que este port já tem, por só avisar a partir da
  página de status; os guardas de página malformada (sem paginação, sem `<h1>` de nome)
  já estão cobertos; e `url_type.ALBUM` -> `url_type is UrlType.ALBUM` conserta um defeito
  que eles criaram num refactor (todo link virava álbum), que este port nunca teve. O
  resto é retomada de download e barra de progresso, que aqui é trabalho do XDM.
- **ZeroHackz/BunkrDownloader-Portable:** 18 commits, os de descoberta vindos do Lysagxra;
  o resto é interface (temas claro e escuro, Linux, AppImage) e versões.
- **ltsdw/gofile-downloader** e **M4p4/EromeDownloader:** sem commits novos.
- **subhra74/xdm:** 307 commits e a release 9.0.13, mas é o projeto Kotlin (veja o passo 3).

Conferido em 2026-11-02: portado o `dddf52d` do Lysagxra, que desfaz os escapes do caminho
do CDN. O restante daquela leva era do lado do download.

Limites conhecidos:

1. A data da **página do item** do Bunkr (`get_item_date`) não foi confirmada numa página
   real nem pelo próprio Lysagxra. Em álbuns vale a data da listagem (`theDate`), que é
   confiável; links de arquivo único podem ficar sem data.
2. **Erome:** o site não respondeu a partir desta rede quando o suporte foi escrito (o
   `curl` nem completa a conexão, enquanto outros sites respondem). A listagem foi testada
   só contra páginas de exemplo, nunca contra um álbum de verdade.
3. **GoFile:** nada pendente. O salt e a fórmula do ltsdw são os mesmos do código daqui.

---

## 7. Como o botão de atualização funciona

O XDM tem **Menu → Procurar atualizações**, que antes abria uma página do autor original.
Agora ele olha as releases **deste fork** e se atualiza sozinho.

### O ciclo

1. Você faz `git push origin master`.
2. O GitHub Actions (`.github/workflows/fork-release.yml`) compila a versão Release, roda
   os testes, zipa a pasta do aplicativo e publica uma release `v<versão>`.
3. A versão é `<APP_VERSION do AppInfo.cs>.<número da execução>`, por exemplo `8.0.25.42`.
   O workflow grava esse número no `AppInfo.cs` antes de compilar, então o app sabe qual
   build ele é. Uma cópia compilada na sua máquina fica com os três números (`8.0.25`), que
   conta como mais antiga que qualquer build do CI.
4. No outro PC, o botão compara, mostra o que mudou (a lista de commits desde a release
   anterior) e, se você confirmar, baixa o zip e instala.

### A instalação

O Windows não deixa um programa sobrescrever os próprios arquivos, então a troca é feita
por um `.cmd` separado, gerado por `ForkUpdateScript.cs`:

1. espera o XDM fechar (até 60 s);
2. copia a pasta atual para um backup em `%TEMP%\xdm-update-<data>\backup`;
3. copia a versão nova por cima;
4. se a cópia falhar, devolve o backup;
5. abre o XDM de novo.

Arquivos que não fazem parte do build (seus `.txt`, configurações soltas na pasta) não são
apagados: a cópia só acrescenta e sobrescreve. O log de cada atualização fica em
`%TEMP%\xdm-update-<data>\update.log`.

### Onde cada coisa está

| O quê | Arquivo |
|---|---|
| Endereço das releases do fork | `XDM.Core/Links.cs` → `ForkLatestReleaseGH` |
| Ler a resposta do GitHub, comparar versões | `XDM.Core/Updater/ForkUpdateCheck.cs` |
| Gerar o `.cmd` que troca a pasta | `XDM.Core/Updater/ForkUpdateScript.cs` |
| Baixar o zip, descompactar, disparar o script | `XDM.Core/Updater/ForkUpdater.cs` |
| Barra de progresso do download | `XDM.Core/UI/ForkUpdaterUIController.cs` |
| Texto da janela de confirmação | chaves `UPD_*` nos arquivos de idioma |
| Publicar a release | `.github/workflows/fork-release.yml` |

### Se der errado

| Sintoma | Provável causa | Onde olhar |
|---|---|---|
| "Não foi possível falar com o GitHub" | sem internet, ou a API recusou | teste `curl https://api.github.com/repos/Erchies/xdm/releases/latest` |
| Diz que já está atualizado, mas você acabou de publicar | o workflow ainda está rodando, ou falhou | aba Actions do repositório |
| "Não foi possível instalar: No permission to write" | o XDM está numa pasta protegida (Program Files) | mova para uma pasta sua, ou rode como administrador |
| Atualizou e o XDM não voltou | a cópia falhou e o backup foi restaurado | `%TEMP%\xdm-update-<data>\update.log` |

---

## 8. Depois de qualquer atualização

1. Rode os testes:
   ```bash
   dotnet test app/XDM/XDM.FileHosts.Tests
   ```
2. Compile o app, com o XDM fechado (senão o `.exe` fica travado):
   ```bash
   dotnet build app/XDM/XDM.Wpf.UI/XDM.Wpf.UI.csproj -c Release
   ```
3. Se mexeu em algo compartilhado com o Linux (`IPlatformUIService`, `Config`), compile também a GTK:
   ```bash
   dotnet build app/XDM/XDM.Gtk.UI/XDM.Gtk.UI.csproj
   ```
4. Abra `app/XDM/XDM.Wpf.UI/bin/Release/net4.7.2/xdm-app.exe` e teste um link real de cada site.
   Feche o XDM antes de compilar, senão o `.exe` fica travado e o build falha.
5. Atualize a tabela do passo 1 com os commits novos. Este comando mostra o commit atual de cada base:
   ```bash
   for r in subhra74/xdm:master ZeroHackz/BunkrDownloader-Portable:release/latest Lysagxra/BunkrDownloader:main ltsdw/gofile-downloader:main M4p4/EromeDownloader:main; do
     gh api "repos/${r%%:*}/commits/${r#*:}" --jq "\"${r%%:*}  \" + .sha + \"  \" + .commit.committer.date[0:10]"
   done
   ```
   Use o commit que você **portou de fato**, não necessariamente o mais recente. Troque também os commits no comando do passo 2.
6. Faça o commit e envie para o seu fork:
   ```bash
   git add -A
   git commit -m "Sincroniza com as bases (GoFile/Bunkr/Erome)"
   git push origin master
   ```
