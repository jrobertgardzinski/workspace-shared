# TODO-2: libka `orchestration` wychodzi z kernela, warstwa zostaje

> **ODŁOŻONY 2026-11-26. NIE WYKONYWAĆ.** Werdykt właściciela z tego samego wieczoru: „Zostańmy
> przy libce i odłóżmy todo2” (`todo.md`, 0.2). Libka `orchestration` zostaje w kernelu. Plik
> zostaje jako zapis rozważonej drogi i inwentaryzacja tego, co w security zależy od libki. Wraca
> do gry tylko na słowo właściciela, a wtedy sekcję 4 trzeba sprawdzić z kodem od nowa.

Plan dla osobnej gałęzi. Wykonawca: Opus w świeżej sesji, bez rozmowy, w której plan powstał.
Spisany 2026-11-26 na stanie `main` = `814953e4` (39 commitów przed `origin/main`, nic niewypchnięte).
Jeśli `main` poszedł dalej, sprawdź najpierw, czy sekcja 4 (lista plików) dalej się zgadza.

## 0. Werdykt właściciela (2026-11-26)

Po dwóch dniach z libką: „Kompletnie nie rozumiem kodu w orchestration!” oraz
„`shared/orchestration` to jest kurewsko fatalne rozwiązanie!”. Pytanie, od którego zaczął się ten
plan: „czy w moim projekcie jest inna, lepsza opcja na przetestowanie transakcyjności
orkiestratorów niż dedykowana libka?”.

Odpowiedź: jest i była tu przed libką. Granicę transakcji trzyma `@InTransaction` na punkcie
wejścia, a dowodem jest test atomowości na prawdziwym Postgresie. Libka (4 moduły, 3164 linie,
jedyny użytkownik: security) znika. Warstwa `security-orchestration` zostaje jako zwykłe klasy.

Ten plan uchyla w `todo.md` werdykty B, C, 5.3–5.11 z 26.11, ustalenia 1.4, 1.5, 1.7 i 1.10
(rodzaje jako typy, port w libce, sama libka, runner) oraz punkty 9.F (część o runnerze), 9.H, 9.L
i 9.M. Ustalenie 1.3 zmienia brzmienie: o transakcji decyduje punkt wejścia w `infrastructure`,
nadal dla całego scenariusza. Zostają: 1.1 i 1.2 (warstwy), 1.6 (efekty poza bazą przez outbox),
1.8 (jako wskazówka, bez typu w kodzie), 1.9 (scenariusz nie woła scenariusza) i 9.K (porty w
`security-usecase`).

## 1. Stan docelowy, kodem

```java
// security-orchestration: scenariusz to zwykła klasa, bez dziedziczenia i bez rekordu Input
public final class RequestPasswordReset {

    public sealed interface Result { … }                      // bez zmian

    public Result execute(
                    Supplier<Email> emailCandidate,
                    Supplier<IpAddress> sourceCandidate) { … } // ciało bez zmian
}

// security-application: serwis woła scenariusz wprost
public RequestPasswordReset.Result requestLink(String email, String ipAddress) {

    return requestPasswordReset.execute(
            () -> Email.of(email),
            () -> IpAddress.of(ipAddress));
}

// security-infrastructure: granicą transakcji jest żądanie
@Post(value = "/request", consumes = MediaType.APPLICATION_JSON, produces = MediaType.APPLICATION_JSON)
@InTransaction
HttpResponse<?> request(HttpRequest<?> httpRequest, @Body Map<String, Object> body) { … }

// security-infrastructure: silnik transakcji jest sprawą tego modułu i nikogo więcej
public interface Transactions {
    <T> T inTransaction(Supplier<T> work);
}

@Singleton
@Requires(beans = DataSource.class)
final class MicronautTransactions implements Transactions {    // TransactionOperations.executeWrite
}

@Singleton
@Requires(missingBeans = DataSource.class)
final class NoTransactions implements Transactions {           // przelotka, jak dziś
}

// security-infrastructure: wiadomość z Kafki i zegar otwierają transakcję same (jak do 26.11 rano)
transactions.inTransaction(() -> {
    if (!processedOutcomes.claim(outcomeId, clock.instant())) {
        return null;                                           // już obsłużone
    }
    report(email, accountDeletionService.completePurge(sagaId, email));
    return null;
});
```

Dowód transakcyjności (już istnieje, zostaje): `ResetRequestAtomicityTest` i
`RegistrationAtomicityTest`. Postgres z Testcontainers, żądanie przez HTTP, drugi zapis celowo
wybucha (`@Replaces` na notifierze), pierwszy zapis ma zniknąć.

### Co zastępuje co

| Co dawała libka | Co zostaje zamiast |
|---|---|
| runner otwiera transakcję scenariusza | `@InTransaction` na metodzie kontrolera; listener, zegar i reaper wołają `transactions.inTransaction` sami |
| kompilator: scenariusza nie da się odpalić poza transakcją | test strażnik (krok 6) i testy atomowości na Postgresie |
| `runOnce` + `Inbox` | `processedOutcomes.claim(id, at)` w transakcji listenera |
| `OrchestrationMetrics` (timer per scenariusz) | nic; metryki HTTP per endpoint daje Micronaut |
| ponawianie po `VersionConflict` | nic; w security nie ma pól wersji |
| `ReadOnly`, `StepByStep`, `ResumableSteps`, `Progress` | nic; zero użytkowników |
| `FakeTransactions`, `InMemoryStore`, kontrakty | testy na Postgresie; w testach bez bazy silnikiem jest `Supplier::get` |

## 2. Decyzje przyjęte domyślnie

Właściciel może skreślić dowolną przed startem. Wykonawca ich nie zmienia sam.

- **D1.** Moduł i warstwa `security-orchestration` zostają. Scenariusz to klasa `final` z publicznym
  `execute` i zagnieżdżonym `sealed Result`.
- **D2.** `execute` bierze Suppliery wprost. Rekord `Input` znika: istniał tylko dlatego, że
  `execute(I)` w libce miał jeden parametr.
- **D3.** `CompensateOverduePurges.execute()` nie ma parametru i oddaje `List<Email>`. Rekord
  `Unlocked` znika.
- **D4.** Migracja `V2__the_inbox_keeps_no_outcome_type.sql` zostaje, `claim(outcomeId, at)` jest bez
  typu. Skasowanie migracji, którą czyjaś baza dev już wykonała, wywraca walidację Flywaya.
- **D5.** Gałąź nie zmienia zachowania. Endpoint, który dziś nie ma `@InTransaction`, dalej go nie
  ma i trafia na listę wyjątków strażnika z powodem. Wyjątek: `/reset-password/request` dostaje znak
  z powrotem, bo traci runner.
- **D6.** Libka `unit-of-work` zostaje (używają jej `account-closure` i portal).
- **D7.** Metryki per scenariusz znikają bez zastępstwa.

## 3. Zanim zaczniesz

- [ ] Gałąź od LOKALNEGO `main`, w worktree:
      `git worktree add .claude/worktrees/orchestration-lib-out -b orchestration-lib-out main`.
      Nie od `origin/main`. Bez pusha, dopóki właściciel nie powie.
- [ ] Przepisywanie historii jest zablokowane (`amend`, `rebase`, `restore`). Błąd naprawia commit
      na wierzchu.
- [ ] W głównym drzewie (`shared/`) leżą niezacommitowane uwagi właściciela w trzech plikach:
      `AccountDeletionService.java` (`// what kind of shit this is? I WANT SUPPLIER PARAMS
      EVERYWHERE!` nad `start`), `PasswordResetService.java` (`// state of the ART` nad
      `requestLink`) i `microservice-email/pacts/microservice-email-microservice-security.json`.
      Nie commituj ich i nie zgub. W gałęzi `start` zostaje nietknięte co do znaku, a w `requestLink`
      zmienia się tylko ciało metody, żeby scalenie z `--autostash` nie trafiło na konflikt.
- [ ] Budowanie, z katalogu worktree:
      `./mvnw -o -pl microservice-security/security-infrastructure -am verify`.
      `verify`, nie `install` (worktree nie nadpisuje `~/.m2`). `-pl microservice-security -am`
      buduje sam pom i zero testów.
- [ ] Baza do porównań, `main` = `814953e4`, Docker włączony: domain 20, config 42, usecase 133,
      orchestration 21, application 140, infrastructure 344. Razem 700, pominięte 3 (testy providera
      Pact). Bez Dockera pominiętych jest 39 i to nie jest pełna regresja.
- [ ] Docker: `systemctl --user start docker-desktop`, po testach `systemctl --user stop
      docker-desktop`. Powiedz o tym w meldunku.
- [ ] Pułapka (`todo.md` 9.N): pierwszy pełny przebieg po zimnym starcie Dockera potrafi paść na
      401 `WRONG_CREDENTIALS` w `RunHttp*` albo `MfaHttpTest`. Powtórz przebieg, zanim uznasz to za
      skutek zmiany. Porównanie z `main`: `git archive` rozpakowany w katalogu tymczasowym.
- [ ] Pułapka: `dependency:analyze` z `failOnWarning` stoi w pomie rodzica security. Zależność
      nieużywana albo użyta bez deklaracji wywraca `verify`, choć testy w IDE przechodzą.
- [ ] Pułapka: testy Pact potrafią przepisać pliki w `pacts/`. Kontrakt się w tym planie nie
      zmienia, więc zmienionych paktów nie commituj.
- [ ] Javadoc i komentarze po angielsku. Tytuły commitów jak dotąd („Security: …, and …”).

## 4. Co się dzieje z każdym plikiem

Ścieżki względem `microservice-security/`, chyba że zaznaczono inaczej. Wersja „sprzed 9.F” to
commit `85bfd579`: `git show 85bfd579:<ścieżka>`.

### Kernel (względem `shared/`)

| Plik | Los |
|---|---|
| `orchestration/` | usunąć cały katalog |
| `orchestration-test/` | usunąć cały katalog |
| `infrastructure-spring-transactions/` | usunąć cały katalog |
| `infrastructure-micronaut-transactions/` | usunąć cały katalog; `MicronautTransactions` przenieść (niżej) |
| `pom.xml` | cztery linie `<module>` i komentarz nad nimi |
| `CLAUDE.md` | cztery nazwy z listy bibliotek kernela |
| `docs/onboarding-guide.md` | akapit o siedmiu warstwach (linie ok. 141–148): bez runnera i rodzajów |

### `security-orchestration`

| Plik | Los |
|---|---|
| `pom.xml` | bez `orchestration` i `orchestration-test`; reszta zostaje |
| `…/passwordreset/RequestPasswordReset.java` | bez `extends AllOrNothing`, bez `Input`; `public Result execute(Supplier<Email>, Supplier<IpAddress>)` |
| `…/account/CompletePurge.java` | to samo; `execute(UUID sagaId, Supplier<Email> emailCandidate)` |
| `…/account/CompensatePurge.java` | to samo |
| `…/account/CompensateOverduePurges.java` | `public List<Email> execute()`; bez `Unlocked` (D3) |
| test `…/passwordreset/RequestPasswordResetTest.java` | wywołania bez `new Input(…)` |
| test `…/account/PurgeOutcomesTest.java` | to samo; siedem przykładów zostaje |
| test `…/account/AccountDeletionSagaContractTest.java` | usunąć (stał na `StepByStepContract`) |
| test `…/ScenarioRulesTest.java` | przepisać, krok 6 |

Javadoc klas: zdanie „All or nothing: … commit together” zostaje jako obietnica, ale mówi, kto ją
trzyma (`@InTransaction` na wejściu albo transakcja listenera), i wskazuje test, który jej dowodzi.

### `security-application`

| Plik | Los |
|---|---|
| `pom.xml` | bez `orchestration` i `orchestration-test` |
| `…/passwordreset/PasswordResetService.java` | bez runnera; ciało `requestLink` jak w sekcji 1 |
| `…/account/AccountDeletionService.java` | bez runnera; `completePurge(sagaId, email)` oddaje `CompletePurge.Result`, `compensate` oddaje `CompensatePurge.Result`, `compensateOverdue()` oddaje `List<Email>`; metody `…Once` znikają; `start` bez zmian |
| test `…/passwordreset/PasswordResetServiceTest.java` | bez runnera |
| test `…/account/AccountDeletionServiceTest.java` | bez runnera i inboksu; test `an_outcome_message_delivered_twice_is_acted_on_once` znika (dowód wraca do `OffboardingOutcomeContractTest`) |

### `security-infrastructure`, kod (pakiet `com.jrobertgardzinski`)

| Plik | Los |
|---|---|
| `pom.xml` | bez `orchestration`, `infrastructure-micronaut-transactions`, `orchestration-test`, `micrometer-core` (był tylko dla `OrchestrationMetrics`); `micronaut-data-tx` zostaje |
| `Transactions.java` | NOWY: publiczny interfejs z jedną metodą `inTransaction` (publiczny, bo używają go `persistence.UnverifiedAccountReaper` i testy z innych pakietów) |
| `MicronautTransactions.java` | NOWY: z `infrastructure-micronaut-transactions`, jako bean, bez `inReadOnlyTransaction` i bez tłumaczenia na `VersionConflict` |
| `NoTransactions.java` | bez `inReadOnlyTransaction` |
| `OrchestrationFactory.java` | usunąć |
| `OrchestrationMetrics.java` | usunąć |
| `InTransaction.java`, `InTransactionInterceptor.java` | zostają; z Javadoca znika zdanie, że to rozwiązanie przejściowe do czasu runnera |
| `PasswordResetController.java` | `@InTransaction` wraca na `request`; komentarz o runnerze znika |
| `OffboardingOutcomeListener.java` | wersja sprzed 9.F: sam otwiera transakcję i sam robi claim. Zmiany względem niej: typy wyników (`CompletePurge.Result`, `CompensatePurge.Result`) i `claim(outcomeId, at)` |
| `AccountDeletionTimeouts.java` | wersja sprzed 9.F: `transactions.inTransaction(accountDeletionService::compensateOverdue)`; loguje `masked(email.value())` |
| `AccountDeletionOrchestrator.java` | bez zmian (`BeginAccountDeletion` zostaje) |
| `BeanFactory.java` | beany `passwordResetService` i `accountDeletionService` bez runnera; bean `compensateOverduePurges` bez zmian |
| `persistence/ProcessedOutcomes.java` | WRACA jako interfejs tego modułu: `boolean claim(String outcomeId, Instant at)`; Javadoc z wersji sprzed 9.F |
| `persistence/JdbcProcessedOutcomes.java` | `implements ProcessedOutcomes`; `claim(outcomeId, at)` |
| `persistence/InMemoryProcessedOutcomes.java` | `implements ProcessedOutcomes`; zostaje jako twin |
| `persistence/ProcessedOutcomeJdbcRepository.java`, `ProcessedOutcomeEntity.java` | bez zmian (D4) |
| `persistence/UnverifiedAccountReaper.java` | tylko import `Transactions` |
| `resources/db/migration/V2__…sql` | zostaje; komentarz w pliku nie mówi już o inboksie runnera |

### `security-infrastructure`, testy

| Plik | Los |
|---|---|
| `OffboardingOutcomeContractTest.java` | wersja sprzed 9.F (claim to zbiór w pamięci, `theSameAnnouncementTwiceIsActedOnOnce` działa na listenerze), z nowymi typami wyników |
| `OffboardingOutcomeDeliveryTest.java` | wersja sprzed 9.F |
| `AccountDeletionTimeoutsTest.java` | wersja sprzed 9.F |
| `AccountDeletionLoggingTest.java` | wersja sprzed 9.F, z `BeginAccountDeletion` i nowymi typami wyników |
| `StaleOutcomeSettlesItsOwnSagaTest.java` | serwis bez runnera; `BeginAccountDeletion` zostaje |
| `SecurityEventPacts.java` | pomocnik `Saga` woła `execute` wprost |
| `…/feature/deleteaccount/HttpDeleteAccountSteps.java` | z powrotem `completePurge(sagaId, email)` i `compensate(sagaId, email)` |
| `…/persistence/BruteForceCountingTest.java`, `BruteForceRaceTest.java`, `SessionLineageRaceTest.java` | tylko import `Transactions` |
| `persistence/ResetRequestAtomicityTest.java` | Javadoc: granicę znowu trzyma znak na metodzie kontrolera; nowa data mutacji z kroku 7 |
| `StoresWithADeadlineEvictThemTest.java` | bez zmian (`InMemoryProcessedOutcomes` zostaje sklasyfikowany) |
| `EveryWritingEndpointIsOneUnitOfWorkTest.java` | NOWY, krok 6 |

Wersje sprzed 9.F importują `Transactions` i `FakeTransactions` z libki. `Transactions` to teraz
interfejs z pakietu `com.jrobertgardzinski`, a w testach bez bazy silnik to
`Transactions passThrough = Supplier::get;` (referencja do metody działa dla generycznej metody
interfejsu, lambda nie).

## 5. Kroki 1–5: security schodzi z libki (jeden commit, zielony)

- [ ] **1. Silnik.** `Transactions`, `MicronautTransactions`, `NoTransactions` w
      `security-infrastructure`. Usunąć `OrchestrationFactory` i `OrchestrationMetrics`.
- [ ] **2. Scenariusze.** Cztery klasy w `security-orchestration` według tabeli. Ciała `execute`
      zostają: `input.x()` zamienia się na parametr `x`.
- [ ] **3. Application.** Oba serwisy bez runnera.
- [ ] **4. Wejścia.** `@InTransaction` na `/reset-password/request`; listener i zegar z własną
      transakcją; `ProcessedOutcomes` wraca; `BeanFactory`.
- [ ] **5. Testy** według tabel. Pomy trzech modułów bez zależności od libki.
- [ ] Sprawdzenie: `grep -rn 'com\.jrobertgardzinski\.orchestration' microservice-security --include=*.java --include=pom.xml`
      nie zwraca nic (pakiet scenariuszy to `com.jrobertgardzinski.security.orchestration`, więc
      nie pasuje). Żaden plik nie importuje `OrchestrationRunner`, `AllOrNothing`, `Inbox`,
      `FakeTransactions`.
- [ ] Pełna regresja security z Dockerem zielona. Commit.

## 6. Krok 6: strażnicy zamiast kompilatora (drugi commit)

- [ ] **`EveryWritingEndpointIsOneUnitOfWorkTest`** w `security-infrastructure`: każda metoda
      kontrolera z `@Post`, `@Put`, `@Delete` albo `@Patch` ma `@InTransaction` albo stoi na liście
      wyjątków z powodem. Obie strony listy sprawdzane, jak w `StoresWithADeadlineEvictThemTest`:
      wyjątek, który dostał znak albo zniknął, też czerwieni test.

```java
/** Writing endpoints that are deliberately not one unit of work, each with its reason. */
private static final Map<String, String> WITHOUT_THE_MARK = Map.of(
        "AdminRolesController.setRoles", "…",
        "AdminSettingsController.set", "…",
        "AdminPasswordPolicyController.set", "…",
        "StepUpController.start", "…",
        "StepUpController.factor", "…");
```

      Te pięć nie ma znaku dziś. Powód wpisz po przeczytaniu use case'u za każdym z nich. Jeśli
      któryś robi dwa zapisy lub więcej, zostaje na liście z powodem `TO THE OWNER: …` i trafia do
      meldunku (D5: gałąź nie zmienia zachowania).
- [ ] **`ScenarioRulesTest`** bez typów libki, dwie reguły:
      1. w `com.jrobertgardzinski.security.orchestration..` każda klasa najwyższego poziomu to nie
         interfejs i ma publiczną metodę `execute` (porty i kroki leżą w `security-usecase`, 9.K);
      2. scenariusz nie zależy od innego scenariusza: żadna klasa z tego drzewa pakietów nie zależy
         od klasy z tego drzewa, która ma inną klasę najwyższego poziomu (dwa scenariusze w jednym
         pakiecie też się liczą, więc reguła po samych pakietach nie wystarczy).
      Reguły `all_or_nothing_does_not_see_the_engine` i `read_only_reads_only` znikają: silnik
      leży w infrastrukturze, a tej warstwy orchestration nie widzi przez zależności Mavena.
- [ ] Commit.

## 7. Krok 7: dowody przez mutację

Każdą mutację cofnij i sprawdź `git diff --stat`, zanim pójdziesz dalej. Wyniki wpisz do meldunku.

- [ ] Zdejmij `@InTransaction` z `PasswordResetController.request`: `ResetRequestAtomicityTest`
      czerwony (Docker). Przywróć: zielony.
- [ ] To samo zdjęcie znaku: `EveryWritingEndpointIsOneUnitOfWorkTest` czerwony.
- [ ] Dołóż interfejs do `orchestration.passwordreset`: reguła 1 czerwona.
- [ ] Niech `CompletePurge` weźmie w konstruktorze `CompensatePurge`: reguła 2 czerwona.

## 8. Krok 8: libka znika z kernela (trzeci commit)

- [ ] Usunąć cztery katalogi i ich linie w `pom.xml` kernela.
- [ ] Usunąć stare artefakty z `~/.m2`, żeby nic nie rozwiązało ich po cichu:
      `~/.m2/repository/com/jrobertgardzinski/{orchestration,orchestration-test,infrastructure-spring-transactions,infrastructure-micronaut-transactions}`.
      Do czasu scalenia `main` buduje je ze źródeł przez `-am`, więc nic mu nie ubywa.
- [ ] `./mvnw -o -DskipTests verify` na całym kernelu (wszystkie moduły, nie tylko security):
      każdy moduł ma się skompilować i rozwiązać zależności bez usuniętych artefaktów. Potem pełna
      regresja security z testami.
- [ ] Portal i formula nie zależą od libki (sprawdzone 26.11 po pomach). Potwierdź grepem po
      `../portal` i `../formula`, bez budowania ich.
- [ ] Commit.

## 9. Krok 9: dokumenty (czwarty commit)

- [ ] `CLAUDE.md` i `docs/onboarding-guide.md` według tabeli.
- [ ] `todo.md`: na górze nowa sekcja z datą wykonania: werdykt z sekcji 0 tego pliku i jedno zdanie,
      co zostało. Sekcje i punkty uchylone (0.B, 0.C, 0: 5.3–5.11, 1.4, 1.5, 1.7, 1.10, sekcja 2,
      sekcja 4, 5.3–5.11, 6.1, regułę o `AllOrNothing` w sekcji 7, 9.F w części o runnerze, 9.H,
      9.L, 9.M) oznaczyć `~~…~~ UCHYLONE <data>` w nagłówku albo na początku punktu. Przy 1.3
      dopisać nowe brzmienie z sekcji 0 tego pliku. Nie kasować: to datowany zapis.
      9.A–9.E, 9.G, 9.I, 9.J i 9.N zostają otwarte; w 9.J skreślić założenie, że `@InTransaction`
      zniknie.
- [ ] Żywe dokumenty poza tym: `grep -rn 'OrchestrationRunner\|AllOrNothing\|orchestration-test' --include=*.md .`
      Datowanych zapisów (`docs/plan-*`, `PRZEGLAD-DDD.md`, stare wpisy backlogu) nie ruszać.
- [ ] `todo-2.md`: odhaczyć wykonane kroki. Nie usuwać bez słowa właściciela.
- [ ] Commit.

## 10. Krok 10: regresja końcowa i oddanie

- [ ] Pełna regresja security z Dockerem na ostatnim commicie. Podaj liczby per moduł i liczbę
      pominiętych. Spodziewane okolice: orchestration 15 (było 21), application 139 (było 140),
      infrastructure 344 plus testy strażnika. Liczby inne niż te wyjaśnij.
- [ ] Docker zgaszony, worktree czysty (`git status --short` pusty).
- [ ] Nie scalaj do `main` i nie pushuj: właściciel ogląda gałąź. Komenda dla niego, z głównego
      drzewa: `git merge --ff-only --autostash orchestration-lib-out`, a po niej `git status` ma
      dalej pokazywać jego trzy zmienione pliki.

## 11. Poza zakresem (nie ruszać w tej gałęzi)

- **O1. Walidacja całego inputu na początku `execute`.** Właściciel chciał ją wymusić w klasie
  bazowej (rozmowa 26.11, propozycja `read`). Bez klasy bazowej nie ma gdzie jej wymusić, więc wraca
  jako konwencja albo wcale. Czeka na jego słowo; razem z nią pytanie, czy throttle ma iść po
  czytaniu inputu (odwraca test `an_unreadable_address_counts_against_the_window`).
- **O2. Pozostałe duże use case'y** (`todo.md` 9.A–9.E) zostają w `security-usecase` z
  `@InTransaction` na kontrolerze. Przenosiny do `security-orchestration` to po tym planie zwykłe
  przeniesienie klasy.
- **O3. „I WANT SUPPLIER PARAMS EVERYWHERE!”** (`todo.md` 9.G): `AccountDeletionService.start`
  zostaje, jak jest.
- **O4. `GET /oauth/callback`** nie ma znaku, a strażnik patrzy tylko na czasowniki piszące.
  Sprawdzić, ile zapisów robi `FederatedSignIn`, i zgłosić w meldunku. Nie naprawiać.
- **O5. Niestabilne logowanie w testach HTTP** (`todo.md` 9.N).

## 12. Meldunek końcowy ma zawierać

- gałąź i listę commitów;
- liczby testów per moduł security z Dockerem i liczbę pominiętych;
- wynik każdej z czterech mutacji z kroku 7;
- listę wyjątków strażnika z powodami, osobno te z `TO THE OWNER`;
- ustalenie z O4;
- wszystko, czego nie zrobiono, wprost.
