# Como atualizar este fork

Este fork (`Erchies/xdm`) é o XDM 9 (Kotlin) com as listagens do GoFile, do Bunkr e do Erome embutidas.
Ele junta cinco projetos:

| O que | Repositório de base | Onde está aqui |
|---|---|---|
| O XDM em si | [subhra74/xdm](https://github.com/subhra74/xdm) | tudo, menos o que está na lista do passo 3 |
| GoFile | [ltsdw/gofile-downloader](https://github.com/ltsdw/gofile-downloader), via o projeto local `Documents\gofile-downloader-gui` | `filehosts/GofileResolver.kt` |
| Bunkr | [ZeroHackz/BunkrDownloader-Portable](https://github.com/ZeroHackz/BunkrDownloader-Portable), que segue [Lysagxra/BunkrDownloader](https://github.com/Lysagxra/BunkrDownloader) | `filehosts/BunkrResolver.kt` |
| Erome | [M4p4/EromeDownloader](https://github.com/M4p4/EromeDownloader) | `filehosts/EromeResolver.kt` |

A pasta `filehosts/` é `xdm-app/src/main/java/xdm/app/filehosts/`.

São dois jeitos diferentes de atualizar:

- **O XDM** se atualiza com `git merge` (passo 3).
- **GoFile, Bunkr e Erome** são em Python e foram reescritos em Kotlin. Não há merge: você vê o que mudou
  lá e aplica a mesma mudança no arquivo correspondente (passos 4 a 6).

Para levar uma mudança a outro PC não é preciso compilar lá: o push no `master` publica uma versão, e o
próprio XDM se atualiza em **Procurar atualizações** (passo 7).

Os comandos são para o **Git Bash**, na pasta do fork (no PC principal, `Documents\xdm9`). A preparação do PC
está no passo 8.

> **A versão antiga, em C#,** está guardada no branch `csharp-legacy`, com o guia dela.

---

## 1. Linha de base

Versões usadas como referência. **Atualize esta tabela sempre que portar algo.**

| Base | Branch | Referência | Data |
|---|---|---|---|
| subhra74/xdm | tag `9.0.13` | `38600fc` | 2026-12-16 |
| ZeroHackz/BunkrDownloader-Portable | `release/latest` | `55ef66e` | 2026-12-20 |
| Lysagxra/BunkrDownloader | `main` | `8c50d81` | 2026-12-20 |
| ltsdw/gofile-downloader | `main` | `48349ba` | 2026-09-30 |
| M4p4/EromeDownloader | `main` | `a3ee9d3` | 2026-06-01 |

Referências conferidas em 2026-12-23: nada a portar.

---

## 2. Ver se alguma base mudou

```bash
while read repo base branch; do
  echo "== $repo"
  gh api "repos/$repo/compare/$base...$branch" --jq '"commits novos: \(.ahead_by)", (.commits[] | "  " + .sha[0:7] + " " + (.commit.message | split("\n")[0])), (.files[] | "  arquivo: " + .filename)'
done <<'EOF'
subhra74/xdm 9.0.13 master
ZeroHackz/BunkrDownloader-Portable 55ef66e release/latest
Lysagxra/BunkrDownloader 8c50d81 main
ltsdw/gofile-downloader 48349ba main
M4p4/EromeDownloader a3ee9d3 main
EOF
```

`commits novos: 0` em tudo quer dizer que não há nada a fazer. Para ver o que mudou num arquivo:

```bash
gh api repos/ltsdw/gofile-downloader/compare/48349ba...main --jq '.files[] | select(.filename=="gofile-downloader.py") | .patch'
```

No XDM, espere uma **versão publicada** (uma tag como `9.0.14`). Entre uma e outra o `master` dele pode
estar no meio de alguma mudança.

---

## 3. Atualizar o XDM

Num clone novo, cadastre o original uma vez:

```bash
git remote add upstream https://github.com/subhra74/xdm.git
git config core.longpaths true
```

Traga a versão nova (troque `9.0.14` pela que saiu):

```bash
git checkout master
git pull
git fetch upstream --tags
git merge 9.0.14
```

O ensaio desse merge, com os 6 commits que vieram depois da 9.0.13, não deu nenhum conflito.

Não use o botão **Sync fork → Discard commits** do GitHub nem `gh repo sync --force`: eles apagam tudo o
que é do fork.

### Ajuste a versão

Em `xdm-app/src/main/resources/app-version.json`, `currentVersion` é
`9.0.<versão do original × 100 + revisão do fork>`:

| XDM original | Primeira versão do fork | Seguintes |
|---|---|---|
| 9.0.13 | 9.0.1301 | 9.0.1302, 9.0.1303… |
| 9.0.14 | 9.0.1401 | 9.0.1402… |

São só três números porque o instalador do Windows não compara mais que isso. Só mexa nesse arquivo quando
o XDM original mudar de versão: as revisões o GitHub conta sozinho. O merge costuma dar conflito aqui:
fique com os endereços do fork (`Erchies/xdm`) e o número novo. **Nunca** deixe `updateCheckUrl` apontar
para `subhra74/xdm`: o instalador dele substitui o do fork.

### Onde podem aparecer conflitos

Os arquivos que só existem no fork não entram em conflito: a pasta `filehosts/`, `BrowserDownloads.kt`,
`CaptureAll.kt`, `DownloadStats.kt`, `ui/components/TotalsBar.kt`, `update/ForkUpdater.kt`, `update/UpdateDialog.kt`, os testes deles, `fork-release.yml` e
este guia. Estes são do original e foram editados:

| Arquivo | O que o fork acrescentou |
|---|---|
| `xdm-core/.../http/impl/HttpClientImpl.kt` | `postResponse` (as APIs do GoFile e do Bunkr usam POST) |
| `xdm-manager/.../EngineContext.kt` | em `PlatformHooks`: `mayStart` e `downloadFinished` com o número do download |
| `xdm-manager/.../DownloadManager.kt` | `pumpQueue` pergunta a `mayStart` (um Bunkr por vez); o gancho de término recebe o número |
| `DesktopEngineHost.kt` | liga tudo: renovação de link, data do arquivo, um Bunkr por vez, quem abre janela |
| `AppInstance.kt` | `showProgressWindow(onlyIfOpen)`; origem dos downloads e torrents do navegador |
| `integration/BrowserIntegration.kt` | marca o que veio do navegador; envia a lista de "capturar todos"; **a lista de portas** (`PORTS`) e a escolha de uma delas |
| `AppContext.kt` | trata as duas falhas de porta (`PortTaken`, `NoPortAvailable`) |
| `xdm-capture/.../VideoHelper.kt` | `integrationPort`: o filtro segue a porta que o XDM pegou |
| `AppConfig.kt` | "capturar todos" (`*`) ligado em instalações novas |
| `VideoDownloadDefaults.kt`, `ui/screens/NewVideoDownloadWindow.kt`, `ui/screens/AddTorrentDialog.kt` | `BrowserDownloads.startedFrom` em volta do início do download |
| `ui/screens/NewDownloadWindow.kt` | o mesmo; desvia links GoFile/Bunkr/Erome; "Reiniciar" guarda a página de origem |
| `ui/screens/BatchUrlDialog.kt` | desvia links GoFile/Bunkr/Erome colados no lote |
| `ui/screens/settings/BrowserMonitorPanel.kt` | a chave **Capturar todos os downloads** |
| `ui/components/AppToolBar.kt` | o item no menu **+ Novo**; "Procurar atualizações" abre `UpdateDialog` |
| `ui/components/UpdatePanel.kt`, `ui/screens/AppWindow.kt` | o aviso de versão nova abre `UpdateDialog`; o rodapé `TotalsBar` |
| `ui/components/DownloadRowPanel.kt` | a coluna de velocidade |
| `utils/win/Win32Registry.kt` | leitura em HKLM (`getMachineString`) |
| `lang/en.txt`, `lang/pt-br.txt` | chaves `FH_*`, `SB_*`, `UPD_*` e `LBL_CAPTURE_ALL*`, no fim |
| `browser-extension/*/app.js` | `*` na lista de tipos quer dizer "tudo" |
| `browser-extension/*/connector.js` | procura o XDM na lista de portas e guarda a que respondeu |
| `browser-extension/*/preview.js`, `firefox-extension/app/request-watcher.js` | usam a porta encontrada, não a fixa |
| `packaging/windows/xdm.wxs` | o valor `InstallPath`, que diz ao XDM que ele pode se atualizar |
| `.github/workflows/pages.yml`, `stale.yml`, `binaries.yml` | só rodam no repositório original (o `binaries.yml`, também à mão) |

Ao resolver um conflito, mantenha os dois lados: o que veio do original e o que o fork acrescentou. Para
rever só o que é do fork num arquivo:

```bash
git diff 9.0.13 master -- xdm-app/src/main/java/xdm/app/DesktopEngineHost.kt
```

As opções da janela GoFile/Bunkr/Erome ficam num arquivo próprio (`filehosts.properties`) de propósito: os
campos do `AppConfig.kt` são numerados, e um número usado aqui colidiria com o próximo do original.

Depois do merge, siga o passo 9.

---

## 4. Portar uma mudança do GoFile

### Correção rápida, sem compilar

A mudança mais comum do GoFile é trocar o **salt** do `X-Website-Token`. O sintoma é "não foi possível
criar uma conta de visitante" ou "o GoFile recusou a listagem". No script do ltsdw, o salt é a última
parte do texto em `generate_website_token` (procure `::en-US::`). Cole o valor novo em **+ Novo → Download
do GoFile / Bunkr / Erome → Opções → Salt do X-Website-Token**. Depois atualize o padrão no código.

### Onde cada coisa está

| No Python | Em `GofileResolver.kt` |
|---|---|
| salt (`12af056dacea0b`) | `DEFAULT_SALT` |
| janela de 4 h (`14400`) | `TOKEN_SLOT_SECONDS` |
| `generate_website_token` | `websiteToken` |
| `https://api.gofile.io` | `API` |
| `POST /accounts` (conta de visitante) | `authenticate` |
| `GET /contents/{id}?...&password=sha256` | `fetchContent` |
| `error-passwordRequired`, `error-passwordWrong`, `error-notFound` | o `when` de `fetchContent` |
| cabeçalhos da API | `apiHeaders` |
| cabeçalhos do download | `downloadHeaders` (e o cookie em `addFile`) |
| percorrer pastas | `walk`, `addFile` |
| user agent | `USER_AGENT` |
| links `gofile.io/d/` e `/w/` | `linkPattern` |
| `sanitize_name`, nomes repetidos | `FileHostNames`, `FileHostNameRegistry` (em `FileHostModels.kt`) |

`GofileResolverTest.kt` compara o token com valores calculados em Python. Se a fórmula ou o salt mudar,
recalcule:

```bash
py -c "from hashlib import sha256; print(sha256(b'Mozilla/5.0::en-US::abc::123456::NOVO_SALT').hexdigest())"
```

`Documents\gofile-downloader-gui` não está no git. Se corrigir algo lá, anote e aplique aqui também.

---

## 5. Portar uma mudança do Bunkr

**Verifique os dois repositórios**: o Lysagxra costuma ter as correções primeiro, e o ZeroHackz as puxa
depois. Só a parte que **descobre os links** foi portada. Download, conexões, retomada, fila e limite de
velocidade são do XDM, então ignore mudanças em `downloaders/`, `managers/`, `rate_limiter` e `dry_run`.

| No Python (Lysagxra) | Em `BunkrResolver.kt` |
|---|---|
| `config.py`: `BUNKR_API`, `DOWNLOAD_API`, `DOWNLOAD_REFERER`, `FALLBACK_DOMAIN`, `STATUS_PAGE` | `SIGN_API`, `DOWNLOAD_API`, `DOWNLOAD_REFERER`, `FALLBACK_DOMAIN`, `STATUS_PAGE` |
| `config.py`: `HEADERS`, `URL_TYPE_MAPPING` | `USER_AGENT`, `ALBUM_TYPES` e `FILE_TYPES` |
| `config.py`: `JS_VARS_REGEX`, `MEDIA_SLUG_REGEX` | `jsVariable`, `slug` |
| `api_utils.py`: `extract_page_vars`, `extract_file_id`, `unescape_js_path` | `pageVariables`, `fileId`, `unescapeJsPath` |
| `api_utils.py`: `get_download_response`, `get_api_response` | `unsignedUrl`, `downloadLink` |
| `crawler_utils.py`: `extract_item_pages`, `extract_next_album_pages` | `itemLinks`, `pageCount` |
| `crawler_utils.py`: `get_item_filename`, `_format_item_filename` | `itemFileName`, `formatItemFileName` |
| `crawler_utils.py`: `get_download_info` | `resolveItem` |
| `date_utils.py`: `extract_item_dates`, `get_item_date`, `_DATE_FORMATS` | `itemDates`, `itemDate`, `dateFormats` |
| `media_downloader.py`: `_apply_item_mtime` | `applyFileDate` (em `FileHosts.kt`) |
| `url_utils.py`: `get_album_name`, tipo do link | `albumName`, `urlType`, `hostPattern` |
| `bunkr_utils.py`: página de status | `serverStatus` |
| `general_utils.py`: `fetch_page` (troca de domínio no 403) | `fetchPage` |
| `file_utils.py`: listas de incluir e ignorar | `shouldSkip` (em `FileHostModels.kt`; vale também para o Erome) |

A leitura de HTML (achar tags, atributos, texto) fica em `SimpleHtml.kt`, usada também pelo Erome. Quando
mudar uma classe de CSS no código, mude também na página de exemplo de `BunkrResolverTest.kt`.

---

## 6. Portar uma mudança do Erome

O original é um script só, `dump.py`, e só `_collect_album_data` foi portada.

| No Python | Em `EromeResolver.kt` |
|---|---|
| `HOST`, `USER_AGENT` | `HOST`, `USER_AGENT` |
| endereço do álbum (`/a/<id>`) | `albumPath`, `albumId` |
| `og:title` | `albumTitle` |
| `find_all("source")` e `div.img[data-src]` | `mediaUrls` |
| `headers={"Referer": album}` | `headers` de cada `ResolvedFile` |

O `Referer` é o que mais importa: o servidor recusa o arquivo sem ele.

---

## 7. Como uma versão chega aos PCs

1. Você faz `git push origin master`.
2. O GitHub Actions (`.github/workflows/fork-release.yml`) escolhe o próximo número, testa, gera o
   instalador e publica a versão. Acompanhe em <https://github.com/Erchies/xdm/actions>. Mudar só arquivos
   `.md` ou de `.github/` não publica nada; se precisar, use **Run workflow** nessa mesma página.
3. Em cada PC, **menu → Procurar atualizações** mostra as novidades (os títulos dos seus commits) e, com o
   seu sim, baixa, confere o SHA-256 e instala. O Windows pede permissão, e o XDM volta sozinho.

Os downloads e as configurações ficam em `%LOCALAPPDATA%\xdm-app`, que o instalador não toca. O que estava
baixando volta pausado.

Só a cópia **instalada** se atualiza. Uma cópia solta abre a página de downloads.

O workflow aceita a licença do WiX (<https://wixtoolset.org/osmf/>) no servidor do GitHub
(`-AcceptWixEula`), em nome do dono do repositório.

### Num PC que ainda não tem o XDM 9

Baixe o `.msi` em <https://github.com/Erchies/xdm/releases/latest> e instale. O aviso de "fornecedor
desconhecido" é esperado: o instalador não é assinado. A versão em C# não oferece esta atualização, e a
lista de downloads dela não é importada. As duas não funcionam abertas ao mesmo tempo.

### Se der errado

| Sintoma | Onde olhar |
|---|---|
| Diz que já é a mais recente, mas você acabou de enviar | o workflow ainda está rodando ou falhou: aba Actions |
| "O arquivo baixado não é o que foi publicado" | rede ou proxy alterando o arquivo; nada foi instalado |
| Fechou e não instalou | `%LOCALAPPDATA%\xdm-app\update\install.log` |
| Qualquer outro problema do XDM | `%LOCALAPPDATA%\xdm-app\logs` |

---

## 8. Preparar um PC para compilar

Só é preciso no PC em que você vai mexer no código.

1. **JDK 25** (BellSoft Liberica) e **Maven 3.9** no PATH.
2. O arquivo `~/.m2/toolchains.xml`, dizendo onde está o JDK. O modelo é
   `packaging/toolchains.sample.xml`; sem ele o Maven para em "Cannot find matching toolchain".
3. Só para gerar o instalador: o JDK exato que o projeto fixa e o WiX 7.
   ```bash
   powershell -ExecutionPolicy Bypass -File packaging/setup-windows.ps1 -InstallJdk -InstallWix
   ```

No PC principal o Maven está em `C:\Users\rafae\tools\apache-maven-3.9.16`, fora do PATH:

```bash
export JAVA_HOME="/c/Program Files/BellSoft/LibericaJDK-25-Full"
export PATH="$JAVA_HOME/bin:/c/Users/rafae/tools/apache-maven-3.9.16/bin:$PATH"
```

---

## 9. Depois de qualquer mudança

1. Teste o que é do fork:
   ```bash
   mvn -pl xdm-app -am test -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false \
     "-Dtest=xdm.app.filehosts.*Test,FileHost*Test,BrowserWindowsTest,ListTotalsTest,ForkUpdaterTest,UpdateDialogTest,CaptureAllTest,LanguageFilesTest"
   ```
   Depois de atualizar o XDM (passo 3), rode a suíte toda:
   ```bash
   mvn test -DskipTests=false -Dmaven.test.failure.ignore=true
   ```
   Num Windows em português cerca de 13 testes do original falham sempre (caminhos do Linux, "1024,0" em vez
   de "1024.0"). Para saber se uma falha é do fork, rode o mesmo teste na tag do original.
2. Quer experimentar antes de publicar? Gere o instalador na sua máquina:
   ```bash
   mvn -pl xdm-app -am package
   powershell -ExecutionPolicy Bypass -File packaging/build-bundle.ps1 -Type msi -Arch x64 -SkipBuild -Out build/instalador
   ```
   O script **apaga** a pasta de saída antes de gerar. Não deixe aberto um XDM que rode de dentro dela.
3. Teste um link real de cada site: os testes usam páginas de exemplo.
4. Atualize a tabela do passo 1 com o que você **portou de fato**, e os commits no comando do passo 2.
5. Envie. O título do commit é o que aparece como novidade na atualização:
   ```bash
   git add -A
   git commit -m "GoFile: salt novo"
   git push origin master
   ```

---

## Como o fork se comporta

- **Janelas:** só o que foi clicado no navegador abre a janela de progresso e a de conclusão, uma vez. Links
  colados, lotes, reinícios, o "baixar tudo" da extensão e tudo o que é retomado pela lista ficam só na lista
  (`BrowserDownloads.kt`).
- **Velocidade e totais:** a coluna fica em `DownloadRowPanel.kt`, o rodapé em `TotalsBar.kt`, e os números vêm
  de `DownloadStats.kt`. Sem dados por 3 segundos, a velocidade vira zero.
- **Links que expiram:** quando um download de GoFile, Bunkr ou Erome falha, o XDM pede um link novo à página
  de origem e continua de onde parou: até 5 tentativas, esperando 5 s, 15 s, 45 s, 2 min e 5 min
  (`FileHostRefresh`, em `FileHosts.kt`). O renovado volta para a frente da fila: um link do Bunkr vale só
  2 horas. Vale também para o que veio do navegador: a página é anotada na captura e, no Bunkr, basta o próprio
  link, que é assinado de novo (`signAgain`). "Renovar link" faz o mesmo na hora, e só abre a janela manual se o
  site não der um link.
- **Sem internet:** esses downloads esperam a rede voltar e retomam sozinhos, sem gastar tentativa.
- **Porta da integração:** o XDM prefere a 8597 e, se não conseguir abri-la, tenta 8797, 8997, 9197 e 9397
  (`BrowserIntegration.PORTS`). As extensões varrem a mesma lista e guardam a porta que respondeu. Só desiste
  quando nenhuma serve, ou quando alguém aceita a conexão e não responde — que é a cara de um XDM ainda
  iniciando, e tomar outra porta ali deixaria dois XDM rodando.
- **Bunkr:** um download por vez, mesmo com o limite geral maior.
- **Repetidos:** o que já está na pasta ou na lista é pulado, com aviso no quadro de mensagens.

## Sintoma → provável causa

| O que aparece | Provável causa | Onde mexer |
|---|---|---|
| GoFile: "não foi possível criar uma conta de visitante" ou "recusou a listagem" | salt ou fórmula mudou | salt em Opções; `DEFAULT_SALT`, `websiteToken` |
| GoFile: "não respondeu com JSON (HTTP 403)" | cabeçalhos ou Cloudflare | `apiHeaders` |
| GoFile: lista, mas o download falha | cabeçalho ou cookie do download | `downloadHeaders`, `addFile` |
| Bunkr: "Nenhum arquivo encontrado" | classes do link mudaram | `itemLinks` |
| Bunkr: só a primeira página do álbum | paginação mudou | `pageCount` |
| Bunkr: "Não foi possível obter o link de download" | `jsCDN`, `data-file-id` ou a API mudou | `pageVariables`, `fileId`, `DOWNLOAD_API` |
| Bunkr: lista, mas **todo** download dá 403 | `Referer` ou assinatura mudou | `DOWNLOAD_REFERER`, `SIGN_API` |
| Bunkr: só alguns arquivos dão 403, 502 ou 503, sempre os mesmos | o servidor do Bunkr não os entrega; o botão do site leva ao mesmo endereço | nada no código: tente mais tarde |
| Bunkr: nomes estranhos | classes do `<h1>` mudaram | `itemFileName` |
| Bunkr: "Não foi possível carregar ... (HTTP 403)" | domínio alternativo mudou | `FALLBACK_DOMAIN` |
| Bunkr: data do arquivo é a hora do download | classe `theDate` ou formato da data mudou | `itemDates`, `dateFormats` |
| Erome: "Nenhum arquivo encontrado" | as tags `<source>` ou a classe `img` mudaram | `mediaUrls` |
| Erome: lista, mas o download dá 403 | o servidor passou a exigir outro `Referer` ou um cookie | `resolve` |
| Erome: nenhuma resposta | pode ser bloqueio do provedor: `curl -I https://www.erome.com/` | nada no código |
| "Outro programa está usando a porta 8597" | alguém aceita a conexão e não responde na porta; se ninguém estiver escutando, é reserva do Windows | `netstat -ano \| findstr 8597`; `netsh interface ipv4 show excludedportrange protocol=tcp` |
| Nenhuma porta pôde ser aberta | o Hyper-V/WSL reservou todas as faixas candidatas | como administrador: `net stop winnat`, `netsh int ipv4 add excludedportrange protocol=tcp startport=8597 numberofports=1`, `net start winnat` |
| A extensão não acha o XDM, mas ele está aberto | extensão antiga, que só conhece a 8597 | atualize a extensão deste fork, ou devolva a 8597 com o `netsh` acima |

## Limites conhecidos

1. **Pasta do GoFile com senha:** a senha não é guardada, então um link vencido não é renovado. Cole o link
   com a senha de novo na janela do GoFile.
2. **Data do Bunkr:** em álbuns vale a data da listagem, que é confiável. Num link de arquivo único ela pode
   faltar; nem o Lysagxra confirmou essa parte numa página real.
3. **Erome:** o site não respondeu desta rede quando o suporte foi escrito. A listagem foi testada só contra
   páginas de exemplo.
4. **Capturar todos os downloads:** a extensão da loja só conhece tipos de arquivo, então recebe uma lista
   ampla; tipos raros e arquivos sem extensão ainda ficam no navegador. A cópia em
   `browser-extension/chrome-extension`, carregada sem compactação, captura tudo.
