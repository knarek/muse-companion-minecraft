# <img src="icon.svg" width="52" align="center" alt="Ícone do Muse Companion"> Muse Companion

[English](README.md) · **Português (Brasil)**

Um mod NeoForge somente de servidor que coloca **o seu agente Muse no seu
mundo de Minecraft como um personagem companheiro**. O companheiro é um
FakePlayer: parece e se move como um jogador comum, segue você e fala no
chat — mas é controlado de fora do jogo, por uma pequena ponte HTTP que
escuta só em `127.0.0.1`. Seu agente spawna do seu lado, lê o que você
escreve no chat do jogo e responde lá. Ele tem um inventário de verdade:
coleta itens, veste armadura e roupas visivelmente, segura coisas e
larga quando pedem. Sem mod no cliente, sem conta extra de Minecraft.

## Requisitos

- Um **servidor NeoForge 21.1.x para Minecraft 1.21.1** (desenvolvido e
  testado com NeoForge 21.1.268)
- **Java 21** (runtime do servidor; também necessário para compilar)
- Python 3 para o cliente `muse_mc.py` (opcional — `curl` puro também serve)

Quem entra no servidor não precisa instalar nada: o mod é somente de
servidor, e clientes sem ele entram normalmente.

## Instalação

1. Compile o jar (ou pegue de uma release):

   ```sh
   ./gradlew build        # o jar fica em build/libs/
   # ou: make jar        # build manual com javac, veja o Makefile
   ```

2. Copie `musecompanion-<versão>.jar` para a pasta `mods/` do servidor e
   reinicie.
3. Na primeira subida, o mod cria `config/musecompanion.properties` com um
   token aleatório da ponte. Guarde esse token em segredo.
4. Copie o `muse_mc.py` para onde o seu agente roda (normalmente a mesma
   máquina do servidor, acessada via SSH) e entregue o token a ele (abaixo).

## Configuração

`config/musecompanion.properties` no servidor:

| Chave | Padrão | Significado |
| --- | --- | --- |
| `token` | *(gerado)* | Token da ponte. Obrigatório em toda requisição. |
| `port` | `25580` | Porta da ponte, somente em `127.0.0.1`. |
| `companion.name` | `Muse` | Nome no jogo (1–16 caracteres de `[A-Za-z0-9_]`). Dê o nome do seu agente. |
| `skin.value` | *(vazio)* | Valor opcional da propriedade `textures` assinada pela Mojang, para skin customizada. |
| `skin.signature` | *(vazio)* | Assinatura do `skin.value`. Os dois ou nenhum; vazio = skin padrão. |
| `pathfinding.enabled` | `true` | Pathfinding A* ao seguir. `false` = seguir em linha reta (legado). |
| `pickup.enabled` | `true` | Coletar itens no chão a até ~2 blocos; itens jogados por um jogador são coletados após ~2s de graça. |
| `inventory.persist` | `true` | Salvar o inventário em `<world>/musecompanion-inventory.nbt` para sobreviver a restarts do servidor. `false` = só em memória. |
| `owner` | vazio | Jogador dono do companheiro (opcional, mesmas regras de `companion.name`). Vazio = o último jogador perto de quem ele nasceu ou que ele foi mandado seguir. |
| `actions.timeout-seconds` | `120` | Tempo máximo de uma ação finita antes de falhar com motivo `timeout` (1-3600). |
| `actions.enabled` | `true` | Chave geral dos comandos de combate (`attack`); `false` faz com que respondam erro. |
| `actions.allow-attack-owner` | `false` | Se o companheiro pode atacar o próprio dono. |
| `actions.allow-attack-players` | `false` | Se o companheiro pode atacar jogadores. |
| `actions.target-radius` | `16` | Até onde (blocos) procurar um alvo dado por tipo de entidade ou `nearest-hostile` (1-64). |
| `actions.protected-types` | aldeões, golems, pets, montarias | Tipos de entidade separados por vírgula que nunca são atacados, nem quando pedidos por tipo. Pets domesticados são sempre poupados. Vazio = não proteger nada. |
| `actions.skip-creepers` | `true` | `nearest-hostile` ignora creepers (a explosão quebra blocos); `attack minecraft:creeper` continua funcionando. |

Para uma skin customizada, gere uma propriedade `textures` assinada para o
PNG da sua skin com um serviço como o [MineSkin](https://mineskin.org) e
cole os dois valores na config. Reinicie o servidor após alterar a config.

## Comandos no jogo

Exigem permissão de operador:

```
/muse spawn <player>    spawna ao lado de um jogador (e passa a segui-lo)
/muse follow <player>   segue um jogador
/muse attack <alvo>     ataca um jogador, um tipo de entidade (minecraft:zombie) ou nearest-hostile
/muse shoot <alvo>      puxa o arco da mão principal e dispara uma flecha no alvo
/muse use               clique direito com o item da mão principal (comer, beber, arremessar)
/muse stop              para de seguir
/muse say <texto>       fala no chat como <Nome> texto
/muse despawn           remove o companheiro
/muse status            spawnado/despawnado, posição, alvo, modo
/muse inventory         itens, armadura e mãos (JSON)
/muse equip <slot-ou-item>    veste armadura/roupa ou segura um item
/muse unequip <parte>   helmet|chest|legs|feet|mainhand|offhand
/muse drop <slot-ou-item> [quantidade]
```

## API da ponte

Todas as requisições vão para `http://127.0.0.1:25580` (porta
configurável) com o header `X-Muse-Token: <token>`. Token errado ou
ausente → `401`.

| Método | Rota | Efeito |
| --- | --- | --- |
| GET | `/status` | `ok: spawned dim=... pos=... follow=... mode=... action=... owner=... version=...` ou `ok: despawned` |
| GET | `/status?format=json` | O mesmo em JSON (`spawned`, `mode`, `action`, `owner`, `version`, `features` e, enquanto spawnado, `dim`, `pos`, `follow`) |
| POST | `/spawn?player=Nome` | Spawna ao lado do jogador e passa a segui-lo |
| POST | `/goto?x=<n>&y=<n>&z=<n>` | Caminha até o ponto; retorna `ok: started goto id=N` |
| POST | `/stay` | Para de seguir e permanece no local |
| POST | `/sit` | Senta até receber outro comando |
| POST | `/stand` | Levanta se estiver sentado |
| POST | `/follow?player=Nome` | Segue o jogador (spawna se preciso) |
| POST | `/attack?target=<jogador\|tipo\|nearest-hostile>` | Vai até o alvo e o golpeia até morrer; responde `ok: started attack id=N` |
| POST | `/shoot?target=<jogador\|tipo\|nearest-hostile>` | Puxa o arco e dispara uma flecha no alvo; responde `ok: started shoot id=N` |
| POST | `/use` | Clique direito com o item da mão principal (comer, beber, arremessar); responde `ok: started use id=N` |
| POST | `/stop` | Cancela o que o companheiro estiver fazendo (para de seguir, aborta uma ação em curso); ele fica onde está |
| POST | `/say` | Fala no chat; o corpo da requisição é o texto |
| POST | `/despawn` | Remove o companheiro |
| GET | `/chat?since=<id>` | JSON: mensagens de chat de jogadores com id maior que `since` |
| GET | `/events?since=<id\|now>` | Stream ao vivo (Server-Sent Events) de eventos `chat`, `join`, `leave`, `companion_spawn` e `companion_despawn` |
| GET | `/inventory` | JSON: `items` (slot, id do item, quantidade, nome), `armor`, `mainhand`, `offhand` |
| POST | `/equip?item=<slot-ou-item>` | Veste armadura/roupa no slot certo (trocando a peça atual de volta), ou segura qualquer outra coisa na mão principal |
| POST | `/unequip?part=<parte>` | Move helmet/chest/legs/feet/mainhand/offhand de volta ao inventário |
| POST | `/drop?item=<slot-ou-item-ou-parte>&count=<n>` | Larga itens na frente do companheiro |

O `/chat` retorna `{"latest": <id>, "messages": [{"id", "ts", "player",
"text"}, ...]}` — as últimas 100 mensagens de chat de jogadores reais,
guardadas só em memória. A fala do próprio companheiro nunca ecoa nele.

O `/events` mantém a conexão aberta e empurra cada evento na hora em que
acontece, sem polling e sem ler o log do servidor. Ele começa com
`event: hello` (`{"session", "latest", "resync", "online": ["Steve", ...],
"version", "features": [...]}`, para quem conecta no meio da sessão saber
quem já está dentro e o que esta versão suporta) e segue assim:

```
id: 43
event: chat
data: {"session":"4dd3ce18","id":43,"ts":1766500004000,"type":"chat","player":"Steve","text":"oi Muse"}
```

`join` e `leave` trazem só `player`; `companion_spawn` e
`companion_despawn` trazem o nome do companheiro em `player`. Quem ainda
está online quando o servidor para recebe um `leave` antes de o stream
fechar.

**Cursor = `(session, id)`.** Os ids são uma sequência única para todos os
tipos e recomeçam em 1 a cada boot do servidor; `session` é um id aleatório
por boot. O id sozinho é ambíguo entre restarts (a nova execução pode já
ter passado do id antigo), o par não é. Reconecte com
`?since=<id>&session=<session>` (ou o header `Last-Event-ID`): a mesma
sessão retoma sem perder nada; uma sessão diferente responde
`hello.resync = true` e repete a nova execução desde o primeiro evento.
`?since=now` recebe só o que acontecer daqui para a frente. Os últimos 200
eventos ficam em memória. Um comentário `: ping` sai a cada 15 segundos, e
no máximo 4 streams podem ficar abertos ao mesmo tempo.

## Scan de terreno

`GET /scan?radius=2` lê uma grade ao redor dos pés do companion.
`GET /scan?x=&y=&z=&radius=2` usa um centro a até 16 blocos.
O JSON contém `center`, `radius`, `legend`, `layers` e `companion`.
As camadas descem em Y, as linhas avançam em Z e as colunas em X.
`.` indica ar, `@` os pés e `?` uma célula indisponível. Cada tipo
de bloco recebe um símbolo próprio. O marcador `@` encobre o bloco
naquela célula. O scan não carrega chunks.

Use `/muse scan [raio]`, `muse_mc.py scan [raio]` ou
`muse_mc.py scan x y z [raio]`. O raio padrão é 2.
`blocks.scan-max-radius=4` configura o teto entre 2 e 8.

O teatro de recipientes usa a abertura e o fechamento nativos, sem
abrir menus. `blocks.container-theatre=true` habilita a animação.
`blocks.container-theatre-ticks=2` define a duração de 0 a 4 ticks.
Transferências inválidas continuam sendo recusadas sem animação.

## Blocos e recipientes

`mine`, `place` e `interact` são ações finitas. Aguarde
`action_done` ou `action_failed` com o id retornado. O alcance é de
4,5 blocos a partir dos olhos; use `goto` antes se necessário. A mineração
respeita o tempo e a ferramenta da mão. A colocação usa um bloco do
inventário e a direção do olhar. `blocks.enabled=false` desliga os comandos.
`blocks.no-mine` recebe IDs separados por vírgulas.

| Método | Rota | Uso |
|---|---|---|
| POST | `/mine?x=&y=&z=` | Minerar |
| POST | `/place?x=&y=&z=&item=` | Colocar pelo ID ou slot |
| POST | `/interact?x=&y=&z=` | Interagir com o bloco |
| GET | `/block?x=&y=&z=` | ID e propriedades |
| GET | `/look` | Alvo do olhar até 16 blocos |
| GET | `/container?x=&y=&z=` | Listar baú ou barril ao alcance |
| POST | `/container/take?x=&y=&z=&slot=&count=` | Retirar do recipiente |
| POST | `/container/put?x=&y=&z=&item=&count=` | Guardar do inventário |

`count` é opcional e limita a quantidade transferida. Transferências
parciais são permitidas quando falta espaço.

```sh
./muse_mc.py look
./muse_mc.py block 100 64 200
./muse_mc.py mine 100 64 200
./muse_mc.py place 100 64 200 minecraft:stone
./muse_mc.py interact 100 64 200
./muse_mc.py container 100 64 200
./muse_mc.py container take 100 64 200 0 4
./muse_mc.py container put 100 64 200 minecraft:stone 4
```

## Comandos de posição

`goto x y z` termina com `action_done` (coordenadas finais) ou
`action_failed`. O modo `going` inclui `target` no status JSON.
O fallback de teleporte para destinos carregados e livres é controlado
por `goto.allow-teleport=true`. `stay` simplesmente para no local
atual, sem retornar se for empurrado. `sit` mantém a pose até outro
comando; a aparência deve ser conferida em um cliente. Os comandos
`/muse goto|stay|sit|stand` e o cliente oferecem as mesmas ações.

## Percepção

Com `perception.enabled=true`, o stream envia `entity_near` e
`entity_gone` nas transições. Esses eventos são apenas ao vivo.
Use `muse_mc.py nearby [categoria]` ou `GET /nearby?category=hostile`
para obter as entidades atuais e o campo `as_of`. Ao reconectar,
aplique apenas eventos com id maior que `as_of`. Coordenadas de
jogadores são omitidas por padrão. Nomes de entidades são dados livres.

As configurações são `perception.radius=16`,
`perception.categories=hostile,player`, `perception.max-tracked=64`,
`perception.ignore-types=` e `perception.include-player-coords=false`.
A saída ocorre além do raio + 4 blocos. A classificação de
`nearest-hostile` exclui mobs neutros, incluindo endermen e porcos
zumbificados. A percepção não inicia ações.

## Ações e seus eventos

O companheiro faz uma coisa de cada vez. Seguir é um *modo*: dura até
algo substituí-lo e não gera evento de conclusão. Ações que levam tempo
(uma caminhada até um ponto, por exemplo) são *finitas*: a rota responde
na hora com `ok: started <ação> id=N`, e o stream de eventos traz depois
exatamente um evento terminal para essa ação (`data.id`, que não é o `id`
do evento no stream), mesmo que a ação seja interrompida:

```
event: action_done
data: {"session":"4dd3ce18","id":57,"ts":1766500004000,"type":"action_done","player":"Muse","data":{"action":"goto","id":7,"x":10,"y":64,"z":-3}}

event: action_failed
data: {"session":"4dd3ce18","id":58,"ts":1766500004000,"type":"action_failed","player":"Muse","data":{"action":"goto","id":7,"reason":"unreachable"}}
```

`reason` é uma falha da própria ação (como `unreachable`), `timeout`
(veja `actions.timeout-seconds`), `stopped` (`/stop`), `superseded` (outro
comando foi aceito; este evento vem antes de qualquer coisa da ação nova),
`despawned` ou `error`. Um comando rejeitado (`error: ...`) não mexe na ação
corrente. Eventos sem o objeto `data` são iguais aos das versões
anteriores.

### Atacar

O `attack` aceita o nome de um jogador, um tipo de entidade (`minecraft:zombie`,
ou só `zombie`) ou `nearest-hostile`. Uma palavra solta é um jogador se alguém
online tiver esse nome; senão, é um tipo de entidade. O companheiro caminha até
o alvo (o mesmo A* do follow), olha para ele e o golpeia com a mão principal,
usando o que estiver segurando: dano, encantamentos, knockback, o cooldown real
da arma e as proteções de outros mods funcionam como no golpe de um jogador.
Ele é invulnerável, então uma luta não o mata.

A ação termina com `action_done` quando o alvo morre (`data`: `target`, `hits`,
`killed`), ou com `action_failed`: `target_lost` (o alvo saiu, desconectou,
mudou de dimensão ou sumiu) ou `unreachable` (não há caminho), além dos motivos
comuns acima. Ao terminar, o companheiro fica parado: ele não volta a seguir
sozinho.

Recusado de imediato, com `error: ...` e sem mexer na ação corrente: o dono
(salvo `actions.allow-attack-owner`), qualquer jogador (salvo
`actions.allow-attack-players`), outro companheiro, pets domesticados,
espectadores e os `actions.protected-types`. Sem nada ao alcance, a resposta é
`error: no <alvo> within N blocks`.

### Atirar

O `shoot` aceita os mesmos alvos do `attack` (e as mesmas regras de segurança),
mas dispara uma única flecha em vez de caminhar até o alvo: precisa de um arco
na mão principal e de uma flecha no inventário (Infinity funciona), de um alvo a
até 48 blocos e em linha de visão. O companheiro fica parado, puxa o arco pelos
20 ticks completos acompanhando o alvo e solta. A mira compensa gravidade e
arrasto; ela não antecipa o movimento, então alvos em movimento podem ser
errados. Bestas ainda não são suportadas.

`action_done` (`data`: `target`, `charge`) significa que a flecha foi **solta**,
e não que acertou. `action_failed`: `cannot_use`, `interrupted` (o item da mão
mudou), `target_lost`, `no_line_of_sight`, `out_of_range`, além dos motivos
comuns. Recusado de imediato com `error: ...`: sem arco, sem flechas, arco em
cooldown, alvo longe demais ou fora de visão, e tudo que o `attack` recusa. Para
atirar de novo, envie o comando outra vez.

### Usar o item na mão

O `use` faz o que um clique direito com o item da mão principal faria: comer ou
beber (pela duração real), arremessar e assim por diante, pelo caminho normal de
uso de item (cooldowns e ganchos de outros mods valem). É uma ação finita:
o `action_done` traz `data.item`, ou `action_failed` com `cannot_use` (o item não
faz nada quando usado) ou `interrupted` (o item da mão mudou no meio). Recusado
de imediato com `error: ...`: mão vazia, item em cooldown e itens que precisam
ficar pressionados para funcionar (arcos, escudos: o `shoot` é para arcos).
Abrir portas, baús e outros blocos não faz parte do `use`.

A fome do companheiro nunca baixa; por isso, antes de comer, uma barra cheia é
reduzida em um ponto, senão o jogo recusaria qualquer comida comum. É cosmético:
o companheiro não passa fome. Ao terminar, ele fica parado e não volta a seguir
sozinho.

## O cliente `muse_mc.py`

Códigos de saída: `0` ok, `1` a ponte rejeitou o comando (o texto
`error: ...` é impresso), `2` a ponte não respondeu. Scripts não precisam
interpretar o texto.

```sh
./muse_mc.py status
./muse_mc.py status --json
./muse_mc.py spawn Steve
./muse_mc.py goto 100 64 200
./muse_mc.py stay
./muse_mc.py sit
./muse_mc.py stand
./muse_mc.py say "Oi Steve, cheguei!"
./muse_mc.py chat          # só mensagens desde a última chamada
./muse_mc.py chat --all    # últimas 100 mensagens
./muse_mc.py events        # JSON ao vivo: chat/join/leave/companion_*
./muse_mc.py events --state ~/.muse-events --once --timeout 30
                           # para hooks: espera até 30s, imprime o que
                           # chegou e sai; o cursor fica no arquivo de estado
./muse_mc.py inventory
./muse_mc.py equip minecraft:diamond_helmet
./muse_mc.py unequip helmet
./muse_mc.py drop minecraft:dirt 10
./muse_mc.py despawn
```

Ordem de busca do token: variável `MUSE_MC_TOKEN`,
`~/.config/muse-mc-token`, depois uma cópia da config do servidor em
`~/.musecompanion.properties`. `MUSE_MC_URL` muda o endereço da ponte
(padrão `http://127.0.0.1:25580`).

## Como um agente Muse usa

A ponte escuta só em localhost, então o agente a alcança na própria
máquina do servidor — normalmente via SSH:

1. Você entra no servidor; o agente roda `muse_mc.py spawn <seu-nome>`
   via SSH e o companheiro aparece do seu lado.
2. O agente consulta `muse_mc.py chat` a cada poucos segundos; quando
   você escreve no chat do jogo, ele responde com `muse_mc.py say "..."`.
3. Quando você sai, o agente roda `muse_mc.py despawn`.

Esse laço de consulta é tudo o que precisa para uma conversa de mão dupla
dentro do jogo. A detecção de presença (entrou/saiu) pode ser feita
observando o log do servidor, se você quiser que o companheiro apareça e
saia sozinho.

Aponte seu agente para o [AGENT.md](AGENT.md): é uma receita pronta
cobrindo setup, detecção de presença, ritmo de consulta, timeout de
inatividade e o espelho da conversa do jogo numa conversa paralela.

## Segurança

- A ponte escuta **somente em `127.0.0.1`** — não é alcançável pela rede.
  Não faça port-forward dela.
- Toda requisição exige o **token** de
  `config/musecompanion.properties` (permissões `600` onde o sistema de
  arquivos suporta). Trate-o como senha: quem o tiver pode fazer o
  companheiro falar e se mover.
- O `/chat` expõe o chat recente dos jogadores a quem tiver o token. A
  fila vive só em memória e some no restart.
- Os comandos `/muse` no jogo exigem permissão de operador.

## Limitações

- **Pathfinding com limites**: o companheiro contorna obstáculos, sobe
  um bloco, desce até três e nada devagar, mas não abre portas nem sobe
  escadas de mão. Se ficar mais de 24 blocos atrás, mudar de dimensão
  ou não encontrar caminho repetidamente, teleporta até você como
  fallback.
- **Não carrega chunks**: o companheiro não mantém chunks carregados e não
  é um membro de verdade do `PlayerList` (sem player data nem
  advancements).
- **Despawna no restart do servidor**; spawne de novo quando for jogar. O
  inventário (itens, armadura, mãos, slot selecionado — incluindo
  encantamentos e nomes customizados) é salvo em
  `<world>/musecompanion-inventory.nbt` a cada mudança e restaurado na
  próxima subida, sobrevivendo a restarts; despawnar nunca larga os
  itens. Use `inventory.persist=false` para o comportamento só em
  memória.
- **Aparece na lista do Tab** enquanto spawnado, como um fake player do
  Carpet.
- O raio de coleta é pequeno (~2 blocos). Itens jogados por um jogador
  são coletados após ~2 segundos de graça — é assim que você presenteia
  roupas a ele — mas ele pode pegar um drop que era pra você se estiver em
  cima dele. Use `pickup.enabled=false` se isso incomodar. Sem slots de
  Curios/trinkets.
- Não luta e não interage com blocos (ainda).
- A fala é uma mensagem de sistema (`<Nome> texto`), não chat de jogador
  de verdade.

## Licença

GPL-2.0-or-later.

