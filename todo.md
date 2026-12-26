# TODO: warstwa orchestration i transakcje (portal memów)

Ustalenia z rozmów z 25–26 listopada 2026. Punkty oznaczone **[propozycja]** to sugestie: potwierdź je ze mną, zanim zaczniesz je wdrażać. Na start przeczytaj sekcję 2 (mapa całości), potem rozstrzygnij sekcję 5, bo od niej zależy reszta.

## 0. Werdykty 2026-11-26

Właściciel po przeczytaniu rekomendacji: „masz jakieś wątpliwości? Jak nie to działaj!”, czyli
cała sekcja 5 i punkty A–E przyjęte według rekomendacji:

- A. Dawny backlog przekrojowy wraca pod ten plan (sekcja „Dawny backlog” na końcu pliku).
- B. Nowa libka `orchestration` w kernelu (`shared`), port `Transactions` w niej. Dwa dzisiejsze
  porty transakcji, `UnitOfWork` (libka `unit-of-work`, używana przez `account-closure` i cztery
  klasy portalu) oraz `TransactionBoundary` (security-infrastructure, z `@InTransaction` na
  kontrolerach), przechodzą na `Transactions` i znikają.
- C. Security stoi na Micronaucie, memes i comments na Spring Boocie, więc obok modułu springowego
  (4.2) powstaje bliźniak micronautowy: `infrastructure-spring-transactions` i
  `infrastructure-micronaut-transactions`. Reguła Enforcera z sekcji 7: framework (Spring,
  Micronaut) tylko w modułach `infrastructure`.
- D. W security sekcja 3 wygląda inaczej niż w memes: `application` jest już cienka (5.2 spełnione),
  a `system` trzyma oba rodzaje. 35 use case'ów wołanych z `application` idzie do
  `security-orchestration`, reszta `system` (sędziowie, kroki `_*`, porty) to `security-usecase`.
  W memes plan pasuje tak, jak jest napisany.
- E. Pierwszy serwis: security. Zaraz po nim memes.
- 5.1: port leży w najniższej warstwie, która go używa (np. `UserRepository` czyta mały
  `VerifyPassword`, więc nie idzie w górę). Podział bazodanowe/zewnętrzne i Reader/Writer: tak.
  Doprecyzowanie po uwadze właściciela nad `PasswordResetNotifier` („nie wiem czy to dobre
  miejsce”): najwyżej do `usecase`, bo werdykt D mówi „porty to `security-usecase`”. Port, którego
  używa tylko scenariusz, leży w `security-usecase`, nie w `security-orchestration` (zob. 9.K).
- 5.3: wariant A. `execute(I input)` ma jeden parametr, więc Suppliery („I WANT SUPPLIER PARAMS
  EVERYWHERE!”) wchodzą do zagnieżdżonego rekordu `Input`, bliźniaka zagnieżdżonego `Result`.
- 5.4: cztery warunki tak; klasa bazowa z wznawianiem według reguły trzech (dziś jedna saga).
  Zbudowana 26.11 mimo reguły trzech, na „No to dokończ” po pytaniu, czy `StepByStep` wspiera
  komunikację asynchroniczną: `ResumableSteps` w libce, zob. 9.L.
- 5.5: `ReadOnly` od razu.
- 5.6: ogniwo ponawiania i `VersionConflict` tak; pole wersji tylko tam, gdzie test 6.3 pokaże
  wyścig.
- 5.7: tak dla memes; w security zdarzenia wychodzą portami powiadomień, których adapterem jest
  outbox (`JdbcOutboxAppender`), i w 5.10 liczą się jako porty bazodanowe.
- 5.8–5.11: tak. Skrzynka odbiorcza powstaje w libce, a w serwisie podłącza się ją tam, gdzie
  orkiestrację odpala wiadomość.

### 0.1 Rodzaj trzyma obietnicę sam (2026-11-26, po południu) [czeka na przegląd]

Właściciel o libce: „ten kod jest chujowy. Nie rozumiem istnienia `AllOrNothing`. On robi za
tag?!”. Robił: trzy puste klasy, a to, co obiecują, siedziało w dwóch `switch`-ach po typie
w ogniwach runnera (`TransactionLink`, `ConflictRetryLink`) i w trzecim w `Orchestration.kind()`.
Odwraca to 2.2 i 5.11, przyjęte wcześniej hurtem („Jak nie to działaj!”):

```java
public abstract non-sealed class AllOrNothing<I, O> extends Orchestration<I, O> {
    @Override
    final O run(Transactions transactions, I input) {   // package-private: woła tylko runner
        return inOneTransaction(transactions, () -> execute(input));  // + ponowienie przy VersionConflict
    }
}

public <I, O> O run(Orchestration<I, O> orchestration, I input) {   // runner
    return metrics.around(orchestration, () -> orchestration.run(transactions, input));
}
```

- Metoda szablonowa (2.2) bez minusa, który ją wtedy odrzucił: silnik przychodzi argumentem od
  runnera, nie konstruktorem scenariusza, więc 5.10 dalej stoi (scenariusz silnika nie widzi).
- Ogniwa (5.11) zniknęły: transakcja, ponowienie i inbox to obietnica `AllOrNothing`, więc
  w runnerze zostały same metryki, a łańcuch z jednego ogniwa nie ma sensu.
- Limit prób przy konflikcie to stała `AllOrNothing` (3). Parametr konstruktora runnera wypadł,
  bo nikt w posiadłości nie podawał innej wartości niż domyślna.
- Enum `Kind` i `kind()` zniknęły (właściciel: „potrzebne nam to przy sealed interfaces?!”):
  `sealed` to już jest lista rodzajów. Etykietę `kind` dla metryk liczy jeden wyczerpujący
  `switch` w `Metrics`, a jej wartości to nazwy klas (`AllOrNothing`, nie `ALL_OR_NOTHING`), jak
  w `result`.

### 0.2 Libka zostaje (2026-11-26, wieczorem)

Właściciel o libce: „Kompletnie nie rozumiem kodu w orchestration!” i „to jest … fatalne
rozwiązanie”. Powstał plan jej usunięcia, `todo-2.md` (granica przez `@InTransaction` na punkcie
wejścia, dowód testem atomowości na Postgresie). Właściciel zapytał jeszcze, czy libka umożliwia
test sagi i czy obsługuje asynchroniczność (tak: zestaw `orchestration-test`, 9.L; w produkcji sam
`runOnce` z `Inbox`), po czym rozstrzygnął: „Zostańmy przy libce i odłóżmy todo2”.

- Libka `orchestration` zostaje w kernelu, w całości. Sekcje 1–9 tego pliku obowiązują dalej.
- `todo-2.md` jest odłożony: nie wykonywać. Zostaje jako zapis rozważonej drogi i jako
  inwentaryzacja tego, co w security zależy od libki.
- Części bez użytkownika (`ReadOnly`, `StepByStep`, `ResumableSteps` z `Progress`, ponawianie po
  `VersionConflict`, adapter springowy) zostają. Padła propozycja usunięcia `ResumableSteps`
  i `Progress` (230 linii, zero użyć); werdyktu o niej nie było. Werdykt zapadł 2026-12-26: usunięte
  („usuń to co zbędne i uprość”) razem z `InMemoryProgress`. Złośliwy broker i podziały na serwisy
  (`AnyBroker`, dawne `Architecture`, teraz `Arrangement`) są w `portal-specs`, jedynym użytkowniku.
- Otwarte zostaje to, od czego zaczął się wieczór: właściciel nie czyta kodu libki swobodnie.

### 0.3 Pakiety libki i `ResumableSteps` jako czwarty rodzaj (2026-12-05)

Właściciel: „ogarnij pakiety w `orchestration`. Teraz jest za płasko.” W trakcie: „wolałbym
`ResumableSteps` na równo w hierarchii dziedziczenia obok `StepByStep`, `AllOrNothing` i
`ReadOnly`. Jak trzeba to użyj kompozycji dla wspólnych części”.

```
com.jrobertgardzinski.orchestration      Orchestration (sealed), AllOrNothing, StepByStep,
                                         ResumableSteps, ReadOnly, OrchestrationRunner, Metrics
├── transaction   Transactions, VersionConflict
├── once          Inbox, Progress
└── listener      OrchestrationListener
```

- Rodzaje i runner zostają w jednym pakiecie: `run` jest package-private (5.3 A: pilnuje
  kompilator), a podklasy klasy `sealed` muszą leżeć w jej pakiecie (moduł nienazwany).
- `ResumableSteps extends Orchestration` (było: `extends StepByStep`), `permits` ma cztery rodzaje.
  Wspólna z `StepByStep` jest tylko jedna linia, `final run` bez transakcji wokół
  (`return execute(input)`), więc kompozycji nie trzeba. Etykieta `kind` w metrykach takiego
  scenariusza to teraz `ResumableSteps`, nie `StepByStep`.
- Importy przepisane w całej posiadłości (`shared` i `portal`); `formula` libki nie używa.

## 1. Ustalenia

1. Biblioteka (np. password) ma 3 warstwy: `domain` → `config` → `usecase`.
2. Serwis (np. security) ma 6 warstw („3 + 3”): `domain` → `config` → `usecase` → `orchestration` → `application` → `infrastructure`, a nad nimi UI.
3. Biblioteki nic nie wiedzą o transakcjach. O transakcji decyduje warstwa `orchestration`, a transakcja obejmuje cały scenariusz, nie pojedynczy krok.
4. Każda orkiestracja należy do dokładnie jednego z dwóch rodzajów:
   - `AllOrNothing`: cały scenariusz w jednej transakcji, błąd w dowolnym kroku wycofuje wszystko.
   - `StepByStep`: każdy krok zatwierdza się osobno, a scenariusz musi sam zadbać o ponowienia, kompensacje albo sprzątanie.
5. Silnik transakcji to własny port `Transactions`. Spring pojawia się dopiero w `infrastructure`.
6. W `AllOrNothing` żadnych efektów poza bazą (Kafka, HTTP, magazyn plików, Elasticsearch). Zdarzenia wychodzą przez outbox.
7. Warstwa `orchestration` dostaje dedykowaną, wąską libkę: tylko orkiestracja i transakcje, bez worka „common”.
8. Kierunek dla `StepByStep`: luźno. Każdy scenariusz sam wybiera, jak dojść do spójności, a całość spinają testy (zob. 5.4 i 6.1). Domyślna droga to outbox: krok zapisuje „co dalej”, a następny krok startuje ze zdarzenia. Tam, gdzie się przyda, dodatkowo zadanie sprzątające jako siatka bezpieczeństwa, np. na to, co utknęło w kolejce nieobsłużonych wiadomości (DLQ, dead letter queue).
9. Orkiestracja nie woła innej orkiestracji, bo inaczej rodzaje się mieszają (np. `ReadOnly` wołające `AllOrNothing` próbuje zapisać w transakcji tylko do odczytu). Scenariusze łączymy zdarzeniami.
10. Runner to jedno miejsce na logi i metryki: nazwa orkiestracji, rodzaj, czas, wynik. Przez port (np. `OrchestrationListener`), a implementacja (np. Micrometer) w `infrastructure`, bo libka nie zna bibliotek do metryk.

## 2. Mapa wzorców GoF: co pilnuje której obietnicy [propozycja]

Każdy element warstwy `orchestration` coś obiecuje. Tabela mówi, który wzorzec GoF (Gang of Four) albo prostsza zasada tej obietnicy pilnuje. Decyzje zapadają razem z sekcją 5.

| Element | Obietnica | Wzorzec | Kto pilnuje |
|---|---|---|---|
| `OrchestrationRunner` | jedno wejście do wszystkich orkiestracji | Mediator | kompilator (5.3 A) albo ArchUnit (5.3 B) |
| `sealed` + metody abstrakcyjne rodzaju | każdy rodzaj trzyma swoją obietnicę | polimorfizm (do 0.1: Odwiedzający przez `switch`) | kompilator |
| `AllOrNothing` | wszystko albo nic | Metoda szablonowa (Template Method), `final run` (0.1) | kompilator |
| atrapa repozytorium | wycofanie zmian w testach | Pamiątka (Memento) | testy |
| `StepByStep` z wznawianiem | wznowienie po awarii, kompensacje | Polecenie (Command) + Pamiątka (Memento) + Metoda szablonowa | testy kontraktowe (6.1) |
| `ReadOnly` | zero zapisów | osobne interfejsy do czytania i pisania (ISP); alternatywa: Pełnomocnik ochronny (Protection Proxy) | ArchUnit (ISP) albo wyjątek w działaniu (Proxy) |
| broker zdarzeń w testach | komunikacja asynchroniczna bez Kafki, ale z jej kłopotami | Obserwator (Observer) z kolejką | testy |

### 2.1 Runner

- Mediator: aplikacja nie woła orkiestracji bezpośrednio, tylko prosi o to runner. Dzięki temu transakcja, metryki i inbox działają zawsze.
- ~~Odwiedzający (Visitor) przez `sealed` + `switch`~~ i ~~Łańcuch zobowiązań (5.11)~~: zastąpione 0.1. Rodzaj ma abstrakcyjne `run` i `kind`, więc nowy rodzaj bez nich się nie skompiluje, a `switch` po typie nie jest potrzebny.
- Obserwator (Observer): `OrchestrationListener` to słuchacz, którego runner powiadamia o każdym przebiegu (1.10).

### 2.2 AllOrNothing

- Od 0.1: transakcję otwiera sam `AllOrNothing`, w metodzie `final run`, a silnik dostaje od runnera argumentem. Poniżej pierwotna ocena, której minus ten kształt omija.
- ~~Domyślnie transakcję otwiera runner, z zewnątrz.~~
- Alternatywa: Metoda szablonowa (Template Method). Klasa bazowa ma metodę wejściową `final`, która otwiera transakcję i woła abstrakcyjne `doExecute`, a podklasa wypełnia tylko środek. Minus: każda podklasa musi wtedy przekazać silnik `Transactions` w konstruktorze, co kłóci się z 5.10 (`AllOrNothing` nie widzi silnika). Dlatego runner wygrywa.
- Pamiątka (Memento) w atrapie: repozytorium w pamięci robi migawkę stanu przed scenariuszem i przywraca ją przy błędzie. Tak działa wycofanie zmian w testach.

### 2.3 StepByStep z wznawianiem (resumability)

- Polecenie (Command): krok to obiekt z `execute` i `compensate`. Command w GoF ma operację cofnięcia (undo), czyli kompensację.
- Pamiątka (Memento): postęp, czyli liczba zatwierdzonych kroków i dane scenariusza, zapisany w bazie.
- Metoda szablonowa: klasa bazowa trzyma szkielet „wczytaj postęp, wykonaj resztę”, a podklasa podaje tylko listę kroków.
- Najważniejsze: postęp zapisujesz w tej samej transakcji co krok. Po awarii licznik pokazuje dokładnie, ile kroków się zatwierdziło, a `resume` rusza od pierwszego niezatwierdzonego.
- Tej samej metody `resume` używasz do startu i do wznowienia. Wywołuje ją zdarzenie (droga z outboxem) albo zadanie sprzątające (1.8).
- Krok z efektem poza bazą (np. wgranie obrazka) może się wykonać drugi raz, więc musi być idempotentny, np. dzięki stałej nazwie pliku.
- Gdy scenariusza nie da się dokończyć, klasa bazowa woła `compensate` dla zrobionych kroków od końca, jak cofanie w edytorze.
- To opcjonalny klocek dla luźnego `StepByStep` (1.8), nie obowiązek. Kiedy go zbudować, zob. 5.4.
- Zbudowane 26.11 jako `ResumableSteps` (9.L). Różnice wobec szkicu: postęp to `Progress.Position`
  (ile kroków stoi i czy trwa cofanie), zapis porównuje i ustawia (`move(process, from, to)`, przegrany
  wyścig to `VersionConflict`), a pamięć ma tylko droga `runner.runOnce(messageId, …)`: id wiadomości
  to id procesu, więc dane scenariusza wiezie sama wiadomość i nie trzeba ich zapisywać.

```java
interface Step<C> {
    void execute(C context);
    void compensate(C context);   // undo z GoF = kompensacja
}

abstract class ResumableSteps<C> {
    private final ProgressStore<C> progress;
    private final Transactions tx;   // konstruktor pominięty

    protected abstract List<Step<C>> steps();

    final void resume(ProcessId id) {
        // ProgressStore.load(ProcessId): Progress<C>
        Progress<C> p = progress.load(id);
        for (int i = p.done(); i < steps().size(); i++) {
            int k = i;
            // Transactions.inTransaction(Supplier<T>): T
            tx.inTransaction(() -> {
                steps().get(k).execute(p.context());
                // ProgressStore.save(ProcessId, int): void
                progress.save(id, k + 1);
                return null;
            });
        }
    }
}
```

### 2.4 ReadOnly

- Preferowane: osobne interfejsy do czytania i pisania, np. `MemeReader` i `MemeWriter`. To nie GoF, tylko zasada segregacji interfejsów (ISP, Interface Segregation Principle). `ReadOnly` dostaje same interfejsy do czytania, więc nie ma `save` do zawołania. Że nie dostanie `MemeWriter`, sprawdza ArchUnit (sekcja 7).
- Przy okazji porządkuje to 5.10: `AllOrNothing` dostaje interfejsy do czytania i pisania, `ReadOnly` tylko do czytania.
- Alternatywa: Pełnomocnik ochronny (Protection Proxy). Repozytorium jest opakowane tak, że każdy zapis rzuca wyjątek. Działa, ale łapie błąd dopiero w trakcie działania programu.

### 2.5 Przykład: droga jednego żądania

Tak wygląda publikacja mema, jeśli przyjmiesz propozycje 5.2, 5.7, 5.8, 5.9 i 5.11:

1. Kontroler w `application` tłumaczy żądanie HTTP na polecenie w języku domeny i prosi runner o wykonanie `PublishMeme`.
2. Runner (Mediator) mierzy przebieg i podaje silnik rodzajowi; `AllOrNothing` otwiera transakcję (0.1).
3. `PublishMeme` (`AllOrNothing`) woła use case'y z biblioteki (np. sprawdzenie tagów wobec polityki) i repozytoria.
4. Repozytorium przy zapisie mema dopisuje do outboxa zdarzenie `MemePublished`, w tej samej transakcji.
5. Transakcja się zatwierdza: mem i zdarzenie trafiają do bazy razem albo wcale.
6. Przekaźnik outboxa w `infrastructure` wysyła `MemePublished` do Kafki z kluczem równym id mema.
7. Konsument w `infrastructure` prosi runner o następny krok, np. moderację (`runOnce`). Inbox pomija duplikat, jeśli zdarzenie przyszło drugi raz.

W testach kroki 6 i 7 zastępuje broker w pamięci (2.6).

### 2.6 Obserwator: symulacja komunikacji asynchronicznej

- Cel: cały łańcuch zdarzeń sprawdzić na najniższym poziomie, bez Kafki.
- Haczyk: Obserwator (Observer) z GoF woła obserwatorów od razu, w tym samym wywołaniu. W symulacji to by kłamało: następny krok odpaliłby się w transakcji poprzedniego, więc `StepByStep` po cichu stałby się `AllOrNothing`, a stanu pośredniego ani awarii między krokami nie dałoby się sprawdzić.
- Dlatego broker w pamięci trzyma trzy zasady:
  1. Dopiero po zatwierdzeniu: zdarzenie trafia do kolejki, gdy transakcja się zatwierdzi, a przy wycofaniu znika. Przekłada je atrapa silnika z outboxa w pamięci (4.3).
  2. Nie od razu: zdarzenia czekają w kolejce, a test sam je przepycha, jedno po drugim.
  3. Złośliwie, na życzenie: duplikat, wstrzymanie zdarzenia, inna kolejność między różnymi kluczami. Wtedy testujesz inbox (5.8), kolejność (5.9) i sprzątanie (1.8).
- Subskrypcja w teście robi to samo co konsument Kafki w `infrastructure`: woła runner z następną orkiestracją.
- Na produkcji zostaje outbox i Kafka, bo zdarzenia trzymane w pamięci giną przy awarii.

```java
// Obserwator w testach: zdarzenia czekają w kolejce,
// a test sam decyduje, kiedy je dostarczyć
final class InMemoryBroker {
    private final Deque<DomainEvent> pending = new ArrayDeque<>();
    private final Map<Class<?>, List<Consumer<DomainEvent>>> observers = new HashMap<>();

    void subscribe(Class<? extends DomainEvent> type, Consumer<DomainEvent> observer) {
        // Map.computeIfAbsent(K, Function<K, V>): V
        observers.computeIfAbsent(type, t -> new ArrayList<>()).add(observer);
    }

    // woła atrapa silnika dopiero po zatwierdzeniu transakcji
    void enqueue(DomainEvent event) {
        // Deque.addLast(E): void
        pending.addLast(event);
    }

    // jeden „tik” asynchroniczności
    void deliverNext() {
        // Deque.removeFirst(): E
        DomainEvent e = pending.removeFirst();
        // Map.getOrDefault(Object, V): V, Consumer.accept(T): void
        observers.getOrDefault(e.getClass(), List.of()).forEach(o -> o.accept(e));
    }

    // złośliwość: to samo zdarzenie przyjdzie dwa razy
    void duplicateNext() {
        // Deque.peekFirst(): E, Deque.addFirst(E): void
        pending.addFirst(pending.peekFirst());
    }
}
```

## 3. Migracja nazw (uwaga na kolejność)

- [x] Stary `system` (małe, jednokrokowe use case'y) przemianować na `usecase`. To **nie** jest nowy `orchestration`.
      Security: `security-system` → `security-usecase` (2026-11-26). Offboarding: 2026-11-28 (portal
      `b792299`). Memes, comments, collections: 2026-12-05 (portal `19ea7c1`).
- [x] Orkiestracje z `application` przenieść do nowej warstwy `orchestration`.
      Security: zrobione 2026-11-27 (9.P). Offboarding: 2026-11-28 (portal `711f9b4`): trzy
      `AllOrNothing` (`OpenOffboarding`, `RecordPurgeConfirmation`, `SweepOverdueSagas`), router przez
      runner, `JdbcTransactions` z nowej libki `infrastructure-jdbc-transactions` (`85dd549d`), bo
      Helidon SE nie ma silnika transakcji. Memes (`f70b117`), comments (`bdaff6b`), collections
      (`e1c30a2`): 2026-12-05, zob. sekcja 10.
- [ ] Porty repozytoriów przenieść zgodnie z decyzją 5.1. Częściowo: porty, których używa tylko
      scenariusz, zeszły do `usecase` (memes: `ObjectStore`, `ImageEncoder`, `ContentFlags`;
      comments: `MemeDirectory`, `CommentModeration`); porty repozytoriów zostały w `domain`.

## 4. Libka dla warstwy orchestration

### 4.1 Moduł główny (tylko JDK)

- [x] Rodzaje orkiestracji (forma zależy od 5.3), port `Transactions`, `OrchestrationRunner`, port `OrchestrationListener`.
- [x] Kontrakt portu `Transactions`: wywołanie w trakcie trwającej transakcji dołącza do niej (tak domyślnie działa Spring), a nie otwiera nowej.
- [x] Testy runnera: `AllOrNothing` idzie przez silnik, `StepByStep` nie; listener dostaje nazwę, rodzaj, czas i wynik.

### 4.2 Moduł springowy [propozycja]

- [x] Implementacja `Transactions` na `TransactionTemplate`. Zależą od niego tylko moduły `infrastructure`.
- [x] Bliźniak na Micronaucie (werdykt C): `MicronautTransactions` na `TransactionOperations`,
      moduł `infrastructure-micronaut-transactions`. Oba adaptery tłumaczą wyjątek konfliktu na
      `VersionConflict` i mają testy na prawdziwym menedżerze transakcji nad H2.

### 4.3 Moduł testowy [propozycja]

- [x] Atrapa `Transactions`, która zachowuje się jak prawdziwy silnik (zagnieżdżone wywołanie dołącza do trwającej transakcji) i umie wstrzykiwać awarie: przerwać scenariusz tuż przed zatwierdzeniem albo po k-tym zatwierdzonym kroku.
- [x] Repozytorium w pamięci, które umie wycofać zmiany (Pamiątka, 2.2).
- [x] Broker zdarzeń w pamięci (Obserwator, 2.6). Atrapa silnika przy zatwierdzeniu przekłada do niego zdarzenia z outboxa w pamięci, a przy wycofaniu je wyrzuca.
- [x] Bazowe testy kontraktowe dla obu rodzajów (6.1).
- [ ] Moduł dołączany tylko do testów (scope test).

### 4.4 Szkic wersji z interfejsami (wariant 5.3 B; wymaga Javy 21+: sealed i switch ze wzorcami)

```java
public sealed interface Orchestration<I, O> permits AllOrNothing, StepByStep {
    O execute(I input);
}

public non-sealed interface AllOrNothing<I, O> extends Orchestration<I, O> {}

public non-sealed interface StepByStep<I, O> extends Orchestration<I, O> {}

// silnik (port): implementacja springowa w 4.2, atrapa w 4.3
public interface Transactions {
    <T> T inTransaction(Supplier<T> work);
}

public record OrchestrationRunner(Transactions tx) {
    public <I, O> O run(Orchestration<I, O> orchestration, I input) {
        return switch (orchestration) {
            // Transactions.inTransaction(Supplier<T>): T
            case AllOrNothing<I, O> a -> tx.inTransaction(() -> a.execute(input));
            // Orchestration.execute(I): O
            case StepByStep<I, O> s -> s.execute(input);
        };
    }
}
```

## 5. Otwarte decyzje

### 5.1 Porty [propozycja]

- [ ] Przenieść interfejsy repozytoriów z `application` do `orchestration`. Orkiestracja woła je w transakcji, a zależności idą tylko w dół.
- [ ] Porty podzielić na dwa pakiety: bazodanowe i zewnętrzne (Kafka, HTTP, magazyn plików, Elasticsearch). Potrzebne do 5.10.
- [ ] Interfejsy repozytoriów podzielić na czytanie i pisanie (np. `MemeReader`, `MemeWriter`), zob. 2.4.

### 5.2 Co zostaje w application [propozycja]

- [ ] Punkty wejścia (kontrolery bez adnotacji) i tłumaczenie danych z zewnątrz na język domeny.

### 5.3 Jak wymusić wołanie przez runner

- [x] Wariant A [propozycja]: klasy abstrakcyjne z `protected execute`, a runner w tym samym pakiecie. Pilnuje kompilator. Koszt: orkiestracja zużywa jedyne `extends` i nie może być rekordem. Furtka: podklasa może zmienić `protected` na `public`, ale to widoczny, świadomy ruch.
- [ ] Wariant B: interfejsy jak w 4.4 i reguła ArchUnit, że `execute` woła tylko `OrchestrationRunner`.

```java
// wariant A
public abstract sealed class Orchestration<I, O> permits AllOrNothing, StepByStep {
    protected abstract O execute(I input);
}
public abstract non-sealed class AllOrNothing<I, O> extends Orchestration<I, O> {}
public abstract non-sealed class StepByStep<I, O> extends Orchestration<I, O> {}
// OrchestrationRunner leży w tym samym pakiecie, więc tylko on może zawołać execute
```

### 5.4 StepByStep: warunki luźnej wersji [propozycja]

- [ ] Każdy krok idzie przez port `Transactions` (własna mała transakcja). Tylko wtedy atrapa widzi granice kroków i może wstrzykiwać awarie.
- [ ] Każdy `StepByStep` przechodzi wspólne testy kontraktowe (6.1).
- [ ] Podział odpowiedzialności: **co** (następny krok, co uznać za porzucone, jak to naprawić) to orkiestracja; **kiedy i jak** (dostarczanie zdarzeń z outboxa, odpalanie z zegara) to `infrastructure`.
- [ ] Sprzątanie jako osobna orkiestracja, np. `CleanUpOrphanImages` (obrazek w magazynie plików bez mema w bazie), odpalana przez `infrastructure` z zegara.
- [x] Klasa bazowa z wznawianiem (2.3): zbudować od razu albo dopiero wtedy, gdy trzeci `StepByStep` będzie wyglądał podobnie do poprzednich (reguła trzech, rule of three).
      Zbudowana 26.11 (`ResumableSteps`, 9.L), zanim powstał trzeci `StepByStep`: na polecenie.

### 5.5 Trzeci rodzaj: ReadOnly [propozycja: od razu, bo portal głównie się czyta]

- [x] `ReadOnly` w `permits`, w porcie `Transactions` metoda `inReadOnlyTransaction`, w runnerze nowy `case`.
- [ ] Strażnik przed zapisami: przede wszystkim interfejsy tylko do czytania (2.4). Atrapa dodatkowo rzuca wyjątek przy każdym zapisie, a w produkcji pilnuje tego transakcja tylko do odczytu.
- [x] Nazwa `ReadOnly`, nie `Query`, bo w `infrastructure` zderzyłaby się ze springowym `@Query`.
- [ ] Licznik wyświetleń poza `ReadOnly`: liczyć zdarzeniem, nie zapisem przy każdym wyświetleniu.

```java
// w wariancie z interfejsami; w wariancie A analogicznie klasa abstrakcyjna
public sealed interface Orchestration<I, O>
        permits AllOrNothing, StepByStep, ReadOnly {
    O execute(I input);
}

public non-sealed interface ReadOnly<I, O> extends Orchestration<I, O> {}

// nowy przypadek w OrchestrationRunner
// Transactions.inReadOnlyTransaction(Supplier<T>): T
case ReadOnly<I, O> r -> tx.inReadOnlyTransaction(() -> r.execute(input));
```

### 5.6 Konflikty współbieżne [propozycja]

- [ ] Pole wersji w agregatach (blokowanie optymistyczne, optimistic locking): przy zapisie baza sprawdza, czy nikt nie zmienił danych w międzyczasie.
- [x] Adapter springowy tłumaczy wyjątek konfliktu ze Springa/JPA na własny wyjątek warstwy `orchestration` (np. `VersionConflict`; nie `ConcurrentModificationException`, bo taki jest już w `java.util`).
- [x] Runner przy konflikcie sam ponawia całe `AllOrNothing`, z limitem prób. To bezpieczne, bo w środku nie ma efektów poza bazą (1.6), więc powtórka nie zostawia śladów na zewnątrz.

### 5.7 Kto wrzuca zdarzenia do outboxa [propozycja]

- [ ] Agregat zbiera swoje zdarzenia domenowe (np. `MemePublished`). Repozytorium przy zapisie agregatu dopisuje je do outboxa w tej samej transakcji, więc nie da się o tym zapomnieć.
- [ ] Repozytorium w pamięci (4.3) zbiera zdarzenia do outboxa w pamięci, żeby testy mogły sprawdzić, co wyszło.

### 5.8 Skrzynka odbiorcza (inbox) w runnerze [propozycja]

- [x] Outbox dostarcza co najmniej raz (at-least-once), więc ten sam krok może przyjść dwa razy. Runner w tej samej transakcji co krok zapisuje identyfikator wiadomości, a duplikat pomija.
- [ ] Dotyczy kroków `AllOrNothing`: nie mają efektów poza bazą, więc pominięcie duplikatu w bazie w pełni wystarcza.

### 5.9 Kolejność zdarzeń [propozycja]

- [ ] Klucz wiadomości w Kafce = id agregatu, żeby kroki jednego agregatu (np. jednego mema) szły po kolei.

### 5.10 Uczciwość AllOrNothing [propozycja]

- [ ] `AllOrNothing` widzi tylko porty bazodanowe i use case'y, a silnika `Transactions` nie widzi wcale. Wtedy nie ma jak zrobić kroku poza transakcją otwartą przez runner.
- [ ] To lista dozwolonych (allowlist), a nie zakazanych: nowy rodzaj portu jest zablokowany, dopóki ktoś świadomie go nie dopuści. Pilnuje ArchUnit (sekcja 7).

### 5.11 Runner jako łańcuch pośredników [propozycja] — ODWRÓCONE 2026-11-26, zob. 0.1

- [x] Transakcja, tryb tylko do odczytu, metryki, inbox i ponawianie przy konflikcie wersji jako osobne ogniwa (Łańcuch zobowiązań, Chain of Responsibility, z dekoratorami; działa jak filtry w Springu).
- [x] Każde ogniwo ma jedno zadanie i własny test, a runner nie rośnie w klasę, która robi wszystko (god class).

## 6. Testy

### 6.1 Testy kontraktowe [propozycja]

Wspólne, w module testowym (4.3). Każda orkiestracja danego rodzaju musi je przejść.

- [x] `AllOrNothing`: atrapa przerywa scenariusz tuż przed zatwierdzeniem, a test sprawdza, że repozytoria, outbox i broker wróciły do stanu sprzed scenariusza.
- [x] `StepByStep`: atrapa najpierw liczy kroki w zwykłym przebiegu, a potem przerywa scenariusz po każdym kolejnym kroku (wstrzykiwanie awarii, fault injection). Po każdym przerwaniu test odpala naprawę (ponowienie, `resume` albo sprzątanie) i sprawdza, że stan jest spójny: wszystko zrobione albo nic.
- [x] `StepByStep`: każdy krok wykonany dwa razy daje ten sam wynik (idempotencja).
- [ ] **Stan 2026-12-03: kontrakty są w libce, ale prawdziwe scenariusze ich nie przechodzą, bo
      nikt ich o to nie pyta.** Właściciel: „ej ale to miała być warstwa pod application, i chyba
      miała mieć nazwę orchestration”. Warstwa jest i tak się nazywa (`security-orchestration`,
      `offboarding-orchestration`), ale test transakcji scenariusza leżał wszędzie poza nią:
      w security w `security-infrastructure` (Postgres, przez HTTP), w offboardingu
      w `offboarding-application` (przez router) i `offboarding-infrastructure`. W
      `security-orchestration` jest 29 `AllOrNothing` i 9 `ReadOnly`; `AllOrNothingContract` nie
      rozszerzał żaden. W `offboarding-orchestration` są 3 `AllOrNothing` i jedynym testem modułu
      jest `ScenarioRulesTest`.
      Pilot: `RequestPasswordResetContractTest` w `security-orchestration` (dwie tabele i outbox
      w jednym `FakeTransactions`, zero frameworka). Dowód mutacją: `AllOrNothing.run` bez
      transakcji czerwieni oba testy kontraktu. Reszta (28 w security, 3 w offboardingu) czeka na
      słowo właściciela o pilocie; offboarding dodatkowo na los niezacommitowanej roboty z 28.11
      w portalu (51 plików, outbox przez `SagaAnnouncer`, otwarte „DO DECYZJI” w
      `microservice-offboarding/todo.md`), która zmienia te trzy scenariusze.
      **STAN 2026-12-26:** offboarding pokryty. W security doszło 5 scenariuszy, które piszą do kilku
      repozytoriów: `ResetPassword`, `ChangePassword`, `ConfirmEmailChange`, `Register`,
      `DeleteNeverVerifiedAccount` (`AllOrNothingScenariosContractTest` na `SecurityWorld`).
      Mutacja: każde repozytorium i outbox po kolei na osobnej bazie czerwieni test. Pozostałych
      nie przejrzano co do liczby zapisów; te z jednym zapisem świadomie pomijamy.

### 6.2 Testy scenariuszy (na atrapie)

- [ ] Np. publikacja mema: zapis tagów się wywala, a mema nie ma w repozytorium.
- [ ] Łańcuch zdarzeń na brokerze w pamięci (2.6): po pierwszym kroku widać stan pośredni (np. mem czeka na moderację), a dopiero `deliverNext()` uruchamia następny krok.
- [ ] Zadania sprzątające: porzucony stan zostaje znaleziony i dokończony albo usunięty.
- [ ] Po `AllOrNothing` w outboxie są oczekiwane zdarzenia (jeśli 5.7 przyjęte).
- [ ] Ta sama wiadomość dostarczona dwa razy (`duplicateNext` w brokerze): za drugim razem krok zostaje pominięty (jeśli 5.8 przyjęte).

### 6.3 Na prawdziwej bazie (Testcontainers)

- [ ] Te same testy na prawdziwej bazie. Sprawdzają to, czego atrapa nie złapie: współbieżność i unikalność.
- [ ] Jeśli 5.6 przyjęte: dwa równoległe `AllOrNothing` na tym samym agregacie. Jedno dostaje konflikt wersji i runner je ponawia.

## 7. Pilnowanie architektury [propozycja]

- [x] Maven Enforcer (bannedDependencies): Spring dozwolony tylko w modułach `infrastructure`.
      Security: Micronaut, Spring i Quarkus zakazane poza `security-infrastructure` (property
      `framework.allowed`). Memes: czeka.
- [ ] ArchUnit: `AllOrNothing` zależy tylko od portów bazodanowych i use case'ów, bez silnika `Transactions` (5.10).
      Security: „bez silnika” stoi (`ScenarioRulesTest`). Lista dozwolonych czeka na podział portów z 5.1.
- [x] ArchUnit: `ReadOnly` zależy tylko od interfejsów do czytania (2.4).
      Security: żaden `ReadOnly` nie bierze klasy `*Writer`; reguła ożyje z pierwszym `ReadOnly`.
- [x] ArchUnit: orkiestracja nie zależy od innej orkiestracji (1.9). Security: `ScenarioRulesTest`.
- [ ] ArchUnit: `AllOrNothing` używa repozytoriów tylko z jednego modułu.
- [ ] ArchUnit, tylko w wariancie 5.3 B: `execute` woła tylko `OrchestrationRunner`.
- [ ] Wygenerować mapę granic: dla każdej `AllOrNothing` lista repozytoriów, których dotyka. Każda para repozytoriów z dwóch różnych serwisów to saga do napisania.

## 8. Poza kodem

- [ ] Zaktualizować artykuł „5 warstw”: 6 warstw („3 + 3”), nowe nazwy `usecase` i `orchestration`.
- [ ] [propozycja] Sekcja 2 jako materiał na osobny artykuł o warstwie `orchestration` i wzorcach, które pilnują jej obietnic.

## 9. Security: co zrobione, co dalej (2026-11-26)

Zrobione (commity `d2a6ca2d`…`0772a284`, bez pusha): libka `orchestration` z modułem testowym i
dwoma adapterami; `security-system` → `security-usecase`; `TransactionBoundary` zastąpiony portem
`Transactions` (`MicronautTransactions`, `NoTransactions`); moduł `security-orchestration` z pilotem
`RequestPasswordReset` (`AllOrNothing` + `Input`, runner w `PasswordResetService`, bez
`@InTransaction` na `/reset-password/request`; dowód: `ResetRequestAtomicityTest` na Postgresie,
czerwony z pilotem jako `StepByStep`); `OrchestrationMetrics` (timer `orchestration.runs`);
Enforcer i `ScenarioRulesTest` (sekcja 7). 696 testów w security, zero pominiętych.

Dalej, pozostałe 34 klasy. **[propozycja]** Pokazuję kształt, zanim pójdzie na rodzeństwo.

- [x] **A. Jedno wejście, pisze → `AllOrNothing` + `Input`** (jak pilot; zrobione 27.11, 9.P): `ChangePassword`,
  `ConfirmEmailChange`, `RequestEmailChange`, `FederatedSignIn`, `ContinueStepUp`, `RemoveFactor`,
  `ResetFactors`, `StepUp`, `ResetPassword`, `Logout`, `RefreshSession`, `RevokeAllSessions`,
  `VerifyEmail`.
- [x] **B. Tylko czyta → `ReadOnly`** (zrobione 27.11, 9.P): `Authorize`, `DescribeCaller`, `CountUnusedRecoveryCodes`,
  `ListFactors`, `ListActiveSessions`, `DisplayNames`, `ListSettings`. `ListSettings` ma dwa wejścia
  (`execute`, `passwordPolicy`), więc rozpada się na dwa scenariusze.
- [x] **C. Dwa wejścia: zewnętrzne (Suppliery, throttle, bramki) i wewnętrzne (gotowe obiekty)**
  (zrobione 27.11 inaczej niż rekomendacja niżej, zob. 9.P):
  `Authentication`, `ContinueAuthentication`, `ConfirmEnrolment`, `EnrolFactor`,
  `GenerateRecoveryCodes`, `Register`, `SetUserRoles`, `StartAccountDeletion`. Wewnętrzne woła tylko
  zewnętrzne, ale testy wołają wewnętrzne bezpośrednio (od 1 do 11 wywołań na klasę). Publiczne
  wewnętrzne wejście w orkiestracji to furtka obok runnera.
- [x] **D. Wewnętrzne wejście woła INNY duży use case** (zrobione 27.11, 9.P) (po przeniesieniu złamałoby 1.9, `ScenarioRulesTest`
  to zatrzyma): `SetPasswordMinLength` → `SetSetting.execute(key, text)`, `Register` →
  `RequestEmailVerification.execute(Email)`, `AccountDeletionSaga` i reaper → `DeleteAccount`.
- Rekomendacja dla C i D jedna: wewnętrzne wejście schodzi do `security-usecase` jako mały use case
  (Twój sposób na współdzielenie logiki), a orkiestracja to bramki i kandydaci plus wywołanie tego
  małego. Testy wewnętrznego wejścia zostają przy małym use casie bez zmian. Nazwy niżej to
  zaślepki:

```java
// security-usecase: sam krok, dla każdego, kto go potrzebuje
public final class StartEmailVerification {              // dziś RequestEmailVerification.execute(Email)
    public Result execute(Email email) { … }
}

// security-orchestration: kandydaci i throttle, potem krok
public final class RequestEmailVerification
        extends AllOrNothing<RequestEmailVerification.Input, RequestEmailVerification.Result> {

    public record Input(
            Supplier<Email> emailCandidate,
            Supplier<IpAddress> sourceCandidate) {
    }

    @Override
    protected Result execute(Input input) {
        // nieczytelny kandydat, throttle → nazwany wariant Result
        // potem startEmailVerification.execute(email)
    }
}
// Register (orkiestracja) woła StartEmailVerification (use case), nigdy RequestEmailVerification.
```

- [x] **E. To nie scenariusz:** `MfaCompliance` (polityka czytana przez `DescribeCaller`, `RemoveFactor`,
  `AuthorizationService`, `JwtAccessTokenMint`) zostaje w `security-usecase`.
- [x] **F. Saga usuwania konta:** `AccountDeletionSaga` rozpada się na kroki. `begin` to mały use case za
  portem `ContentPurge`. `completePurge` i `compensate` to `AllOrNothing` odpalane przez
  `OffboardingOutcomeListener` przez `runOnce`: jego dzisiejsza tabela „już obsłużone” (claim po
  `outcomeId`) to dokładnie `Inbox` z 5.8, więc przechodzi na port. `compensateOverdue` to
  `AllOrNothing` z zegara (`AccountDeletionTimeouts`). Sama saga dostaje kontrakt `StepByStep`.
  Zrobione 26.11: `BeginAccountDeletion` (usecase), `CompletePurge`, `CompensatePurge`,
  `CompensateOverduePurges` (orchestration, pakiet `account`). `AccountDeletionService` daje je
  runnerowi: wynik z id przez `completePurgeOnce`/`compensateOnce` (`runOnce`), wynik bez id przez
  `run`, jak dotąd bez ochrony przed duplikatem. Listener i zegar nie otwierają już transakcji.
  `JdbcProcessedOutcomes` implementuje `Inbox`, interfejs `ProcessedOutcomes` zniknął, kolumna
  `outcome_type` (nikt jej nie czytał, a inbox zna tylko id) odchodzi migracją V2; bez datasource
  jest twin `InMemoryProcessedOutcomes`. Kontrakt `StepByStep` całej sagi:
  `AccountDeletionSagaContractTest` (krok żądania, potem wynik portalu przez `runOnce`; naprawa to
  ponowna dostawa wyniku i sweep zegara). Wbrew H nie potrzebował fałszywek z rollbackiem: kontrakt
  zabija proces PO commicie albo powtarza transakcję, a na to wystarczą gołe mapy.
- [x] **G. „I WANT SUPPLIER PARAMS EVERYWHERE!”** (zrobione 27.11 według rekomendacji, 9.P) (komentarz nad `AccountDeletionService.start`): przy
  przenosinach każdy parametr wchodzi do `Input` jako Supplier, także `Caller`
  (`Supplier<Caller>`, odmowa konstrukcji to nazwany wariant) i token. Pytanie: token jako
  `Supplier<AccessToken>`, czy zostaje `String`, bo `null` znaczy „brak elewacji”, nie „błąd”?
  Rekomendacja: `Supplier<AccessToken>`, a brak tokena to ten sam wariant co brak elewacji.
- **H. Testy kontraktowe (6.1) dla security** wymagają fake'ów repozytoriów, które cofają zmiany
  (`InMemoryStore` z `orchestration-test`). Dzisiejsze `Fake*Repository` i `InMemory*` to gołe mapy.
- **I. Porty (5.1):** podział na bazodanowe i zewnętrzne oraz Reader/Writer razem z B; potem lista
  dozwolonych w `ScenarioRulesTest`.
- [x] **J.** `@InTransaction` i `InTransactionInterceptor` znikają z ostatnim endpointem. Zniknęły 27.11.
- [x] **K. W orchestration tylko scenariusze.** Pilot zabrał `PasswordResetNotifier` ze sobą do
  `orchestration.passwordreset` według litery 5.1 („najniższa warstwa, która go używa”). Wrócił do
  `usecase.passwordreset`, obok bliźniaków `EmailVerificationNotifier` i
  `RegistrationNoticeNotifier`, które implementuje ten sam `OutboxMailNotifiers`. Inaczej każdy z 34
  scenariuszy wciągałby swoje porty w górę (z `CodeChannel` jego fałszywka z test-jara
  `security-usecase`), a C/D sprowadzałyby je z powrotem przy wydzielaniu kroku. Pilnuje
  `ScenarioRulesTest.the_layer_holds_scenarios_only`: każda klasa najwyższego poziomu w module to
  `Orchestration` (dowód: zabłąkany interfejs w `orchestration.passwordreset` ją czerwieni).
  Przy okazji upraszcza I: lista dozwolonych to pakiety `security-usecase` i `domain.repository`.
- [x] **L. `StepByStep` a komunikacja asynchroniczna** (pytanie właściciela 26.11, potem „No to
  dokończ”). Libka: `ResumableSteps<I>` (krok = `Step` z `execute` i `compensate`; krok, który nie
  może iść dalej, rzuca checked `CannotContinue` i stojące kroki cofają się od końca, każdy we
  własnej transakcji) oraz `runner.runOnce(messageId, steps, input)`: wiadomość jest procesem, a jej
  `Progress` (nowy port, bliźniak `Inbox`) przesuwa się w transakcji kroku. Ponowna dostawa idzie od
  pierwszego niezatwierdzonego kroku albo dalej cofa, skończony proces to `Duplicate`; praca każdego
  kroku na bazie trafia raz, efekt poza bazą nadal musi być idempotentny. Dowód:
  `ResumableStepsChainTest` (śmierć procesu po każdym commicie, w przód i przy cofaniu; czerwony w
  pięciu miejscach z zapisem postępu w osobnej transakcji). W security nikt jeszcze nie dziedziczy po
  `ResumableSteps`: saga usuwania konta to łańcuch `AllOrNothing` łączonych zdarzeniami (F).
- [ ] **M. [obserwacja] Jeden inbox, dwa scenariusze na tę samą wiadomość.** `AllOrNothing.runOnce`
  pyta `Inbox` o samo id wiadomości. Gdyby dwie subskrypcje w jednym serwisie odpalały na tę samą
  wiadomość dwa różne scenariusze, drugi dostałby `Duplicate`. Dziś to się nie zdarza (wyniki portalu
  mają różne id per typ), a `ResumableSteps` już klucze procesu poprzedza nazwą scenariusza. Naprawa
  w libce: klucz `nazwa scenariusza + id`; w security wymaga to szerszej kolumny niż `varchar(36)`.
- [ ] **N. [obserwacja] Logowanie w testach HTTP bywa odrzucane.** 26.11, przy pełnych przebiegach
  security z Dockerem: dwa pierwsze przebiegi po zimnym starcie Docker Desktop (gałąź F/L) padły na
  401 `WRONG_CREDENTIALS` przy logowaniu zaraz po rejestracji, w różnych klasach (`RunHttpPasswordPolicyTest`,
  `RunHttpVerifyEmailTest`, `RunHttpChangePasswordTest`, `RunHttpAuthenticateTest`, potem samo
  `MfaHttpTest`). Te same klasy osobno: zielone. Trzy kolejne pełne przebiegi (dwa na czystym `main`,
  jeden na gałęzi) i czwarty z kontraktem sagi: zielone. Zmiany F i L nie dotykają logowania ani
  stanu statycznego; przyczyna nieznana. `Rejected` zlewa trzy powody (brak konta, złe hasło,
  trwające usuwanie), więc pierwszy krok to zalogować, który z nich padł.
- [ ] **O. [propozycja] Cały input czytany na początku.** Właściciel 26.11 o
  `RequestPasswordReset#execute`: „sprawdza source, wywala błąd, potem sprawdza jakiś throttle,
  wywala błąd, potem sprawdza email, wywala błąd, na koniec coś tam robi. Wolałbym walidować input
  na samym początku. Może nawet wymusimy to w abstract class?! Najlepiej na najwyższym poziomie.
  W ten sposób … za jednym zamachem naprawimy cały input”. Kształt pokazany w rozmowie i
  niezatwierdzony: `Orchestration<I, V, O>` z `protected abstract V read(I input) throws
  UnreadableInput`, wołanym w `run` przed transakcją; scenariusz czyta wszystkich kandydatów, także
  po pierwszej porażce, i odpowiada jednym `Result.Unreadable(List<InputError>)`; `execute(V)`
  dostaje gotowe obiekty. Cena do werdyktu: throttle idzie wtedy po czytaniu inputu, co odwraca
  test `an_unreadable_address_counts_against_the_window`. Czeka na słowo właściciela.
- [x] **P. Security sfinalizowane: orchestration i application (2026-11-27).** Właściciel:
  „kontynuujemy prace nad wdrazaniem 6 warstw. Najpierw sfinalizuj security: ochestrate, potem
  application. Potem zajmiemy się offboardingiem”. Zrobione bez werdyktu w 9.O: scenariusze mają
  dzisiejszy kształt `execute`, a `read` wejdzie na wierzch, jeśli padnie „Koduj”.
  - A i B: wszystkie duże use case'y, które woła `security-application`, są w
    `security-orchestration`. Razem z pilotem i krokami sagi to 29 `AllOrNothing` i 9 `ReadOnly`,
    każdy z rekordem `Input`. Trzy nowe scenariusze powstały tam, gdzie serwis sięgał niżej wprost:
    `DeleteNeverVerifiedAccount` (reaper nie otwiera już transakcji), `CheckMfaFloor` (filtr
    autoryzacji), `ListPasswordPolicy` (drugie wejście `ListSettings`).
  - C, inaczej niż rekomendacja: wewnętrzne wejście, którego używa tylko klasa i jej testy, straciło
    `public` i zostało w scenariuszu (`Authentication`, `ContinueAuthentication`, `EnrolFactor`,
    `ConfirmEnrolment`, `SetUserRoles`, `Register`). Furtkę obok runnera
    zamyka widoczność. Mały use case pod spodem musiałby mieć własny `Result`, a scenariusz
    przepisywałby go 1:1 na swój, czyli `Outcome`. Testy tych wejść pojechały do pakietu scenariusza.
  - D, w kształcie sędziego z 10.11 (wartość albo nic, wyjątek checked na odmowę):
    `StartEmailVerification` (dla `Register`), `StoreSetting` (dla `SetSetting` i
    `SetPasswordMinLength`; zniknął `switch` przepisujący `SetSetting.Result` 1:1) i
    `MintRecoveryCodes` (z `normalise`, który czyta `MfaChain`) oraz `CloseAccount` (blokada konta
    i prośba o purge; wołał ją wprost pakiet `portal/account-closure-2`, poprawiony w `7b9deff`).
    `StepUp.windowOf` zeszło do
    `StepUpStore.windowOf`, bo strażnik 1.9 złapał `ContinueStepUp` na wołaniu innego scenariusza.
  - Kroki logowania bez `_`: `Authentication` pojechało wyżej, a jego kroki zostały w
    `security-usecase`, więc są publiczne, a ADR 0002 daje typowi publicznemu zwykłą nazwę:
    `BruteForceGuard`, `CleanBruteForceRecords`, `GenerateSession`, `UpdateBruteForceRecords`,
    `RequireVerifiedEmail`, `AccountStillSignsIn`. To były jedyne klasy z `_` w posiadłości, więc
    ADR 0002 nie ma dziś żadnego przypadku. `AuthenticationFactory` zniknęło: składa
    `BeanFactory`, a w testach application pomocnik `SignIns`.
  - J: żaden kontroler nie ma `@InTransaction`, adnotacja i `InTransactionInterceptor` skasowane.
  - Application nie widzi `security-usecase`: zależność jest w zakresie `test`, więc serwis, który
    zawołałby use case z pominięciem runnera, się nie skompiluje. Glue Cucumbera idzie przez runner
    (zewnętrzne wejścia, throttle wyłączony zerem jak dotąd).
  - G (osobny commit): `Supplier<Caller>`, `Supplier<AccessToken>` i `Supplier<RefreshToken>` w
    każdym `Input`. Nieczytelny wywołujący to wariant `UnreadableCaller` (brzeg:
    `401 NOT_AUTHENTICATED`, jak filtr). Nieczytelny token przy bramce step-up to `StepUpRequired`,
    jak brak elewacji (nowe domyślne `SessionElevation.consume(Supplier<AccessToken>, …)`); w
    `StepUp`, `RefreshSession` i `Logout` to wariant `UnreadableToken`. Cztery `ReadOnly`, które
    oddawały gołą wartość, mają nazwany wynik (`Profile`, `Factors`, `Unused`, `Sessions`).
    `SessionRefreshRequest` (jednopolowe opakowanie tokena) skasowany. Gołe `String` zostały tam,
    gdzie domena nie ma typu: `ticket`, `proof`, `target`, `key`, `text`.
  - Otwarte zostaje 9.O (czytanie inputu na początku), 9.H (fałszywki z rollbackiem dla 6.1) i 9.I
    (porty bazodanowe i zewnętrzne, Reader/Writer, potem lista dozwolonych w `ScenarioRulesTest`).
- [ ] **Q. [propozycja] Nazwa `AllOrNothing` obiecuje za dużo** (uwaga właściciela 27.11: „orchestrate,
  i te jego step by step, all or nothing oraz readonly to w przypadku offboarding, gdzie uzywa sie
  repozytoriow z memow, z security, z komentarzy itd. to myslenie zyczeniowe … Bardziej
  "transaction for monolith, saga / 2pc for microservices"”). Diagnoza: mechanizm tego nie obiecuje,
  `Transactions` to jedno źródło danych jednego serwisu, a offboarding już jest sagą (ADR 0007:
  lokalna transakcja w każdym uczestniku, w security `CompletePurge` i `CompensatePurge` jako
  `AllOrNothing`, `microservice-offboarding` jako koordynator, Kafka, kompensacja i timeout).
  Obiecuje nazwa. 2PC odradzam: Kafka nie ma XA, a koordynator, który
  padnie, trzyma blokady we wszystkich bazach. Rekomendacja: zasięg w nazwie, jedna zmiana nazw w
  libce i w security, bez zmiany zachowania:
  ```java
  public abstract sealed class Orchestration<I, O> permits LocalTransaction, Saga, ReadOnly { … }
  // AllOrNothing → LocalTransaction: jedna baza jednego serwisu, wszystko albo nic
  // StepByStep   → Saga: każdy krok osobno, spójność przez ponowienia i kompensacje (też między serwisami)
  // ResumableSteps → ResumableSaga
  ```
  Czeka na słowo właściciela, potem offboarding.
  **Wycofane 27.11.** Właściciel: „Jak się przed tym zabezpieczyć? Może jakiś rename dla all or
  nothing na kurwa local transaction. Bez sensu.” Nazwa niczego nie pilnuje; zabezpieczeniem jest
  reguła z 9.R.
- [ ] **R. [propozycja] Czego dotyka `AllOrNothing` i czego rollback nie cofnie** (pytanie właściciela
  27.11: „Czy teraz mamy możliwość objąć transakcję rozproszoną klasą abstrakcyjną all or nothing?
  … Jak się przed tym zabezpieczyć?”). Napisać się da, kompilator i testy przepuszczą; objąć nie:
  rollback cofa tylko bazę serwisu. Spis: każdy port osiągalny z 29 scenariuszy `AllOrNothing`
  (pola i parametry konstruktora, przez interfejs do każdej jego implementacji), 22 porty, według
  adaptera produkcyjnego:
  1. **Baza serwisu, rollback cofa:** `UserRepository`, `SessionRepository`,
     `EnrolledFactorRepository`, `MailedLinkRepository`, `AuthenticationBlockRepository`,
     `RejectedAuthenticationRepository`, `AccountDeletionSagaStore`, `SettingsRepository` (tabela).
  2. **Outbox, rollback cofa** (wiersz w tej samej bazie, wysyłka po commicie; to jedyna droga do
     innego serwisu z wnętrza transakcji): `EmailVerificationNotifier`, `PasswordResetNotifier`,
     `RegistrationNoticeNotifier`, `ClosureAnnouncer`, `ContentPurge` (przez `BeginAccountDeletion`),
     `CodeChannel` dla kodu mailem (`OutboxEmailCodeChannel`).
  3. **Czyste obliczenie, nie ma czego cofać:** `HashAlgorithmPort`, `RecoveryCodeHasher`,
     `SettingCatalog`.
  4. **Pamięć procesu, rollback NIE cofa:** `SessionElevation`, `StepUpStore`,
     `PendingAuthenticationStore`, `EnrolmentChallengeStore`, `SpentTotpSteps` (w produkcji
     `ConcurrentHashMap`, adaptera JDBC nie ma) oraz odświeżenie migawki w `SettingsRepository`
     (`snapshot.refresh()` przed commitem). Przykład: `SetUserRoles` zużywa elewację, transakcja
     pada, zmiany nie ma, a elewacji też już nie.
  5. **Sieć, rollback NIE cofa, a ponowienie powtarza:** `CodeChannel` dla SMS
     (`HttpSmsCodeChannel`, POST do `microservice-sms` przed zapisem challenge'a). Osiągalny z 7
     scenariuszy: `Authentication`, `ContinueAuthentication`, `FederatedSignIn`, `StepUp`,
     `ContinueStepUp`, `EnrolFactor`, `ConfirmEnrolment`. Konflikt wersji to do 3 SMS-ów, ważny
     ostatni; commit, który padnie, to kod do challenge'a, którego nie ma. Javadoc adaptera („the
     challenge is already stored, so nothing is half-committed”) mija się z kodem.

  Dzisiejszy `ScenarioRulesTest` tego nie widzi: `StepUp` → `MfaChain` → `FactorRegistry` →
  interfejs `AuthFactor`; `CodeChannel` trzyma dopiero implementacja `CodeFactor`.
  Rekomendacja, kolejno:
  - **Reguła w `ScenarioRulesTest`** (spis z dzisiaj jako test): każdy port osiągalny z
    `AllOrNothing` jest oznaczony w libce `orchestration` jako cofany z transakcją (baza albo
    outbox) albo bez efektu (czyste obliczenie). Nowy port bez oznaczenia czerwieni test, czyli
    lista dozwolonych, nie zakazanych. Sześć dzisiejszych przecieków (4 i 5) to wyjątki wypisane w
    teście z powodem; lista może tylko maleć.
  - **SMS przez outbox**, jak kod mailem (`OutboxEmailCodeChannel` już jest).
  - **Pięć magazynów MFA do bazy** (adaptery JDBC). Przy okazji przestają być przywiązane do
    jednej instancji serwisu.
  **Stan 28.11:** wiersz 5 (SMS) naprawiony w `ad54f45d`, wiersz 4 (pięć magazynów MFA) w
  `27c1fa23`. Zostaje odświeżenie migawki w `SettingsRepository` (`snapshot.refresh()` przed
  commitem) i reguła z pierwszej rekomendacji; jej rolę przejął `Estate` z 9.S.
  Transakcja rozproszona (offboarding) to nadal saga z ADR 0007: każdy uczestnik ma swoje
  `AllOrNothing` pod tą samą regułą, a między uczestnikami idą wiadomości z outboxa.

  **Poprawka tego samego dnia** (właściciel: „I tutaj może byśmy użyli jakiegoś frameworka do
  dependency injection … Coś jakby mały Spring. Ale jeszcze przed podjęciem decyzji o
  mikroserwisach albo o monolicie. … jak zapobiec temu, że oznaczamy all or nothing, a się okazuje,
  że to jest transakcja rozproszona? Pewnie archunit, co?”). Oznaczenie portu jest złe: ten sam
  port bywa lokalny albo zdalny zależnie od wdrożenia. W monolicie `MemeRepository` offboardingu to
  JDBC na wspólnej bazie i jedna transakcja jest uczciwa, a w mikroserwisach to klient HTTP. Kod
  scenariusza się nie zmienia, zmienia się okablowanie. ArchUnit widzi klasy, a nie okablowanie.
  Dowód z dzisiaj: żaden test nie uruchamia `HttpSmsCodeChannel`, bo wszystkie 33 klasy testów
  startują w środowisku `test`, gdzie stoi `CapturingSmsCodeChannel`.
  Kontener DI już jest: Micronaut w security, Spring w portalu, a `BeanFactory` to miejsce, gdzie
  zapada decyzja monolit czy mikroserwisy. Drugiego frameworka nie trzeba. Strażnik w dwóch
  częściach:
  - **ArchUnit, statycznie, w module infrastruktury:** każdy adapter portu nosi jedno z trzech
    oznaczeń z libki `orchestration`: cofany z transakcją (JDBC albo outbox), bez efektu (czyste
    obliczenie) albo poza transakcją (sieć, pamięć procesu). Adapter bez oznaczenia czerwieni
    build.
  - **Test okablowania, dla każdego wdrożenia:** test składa prawdziwe okablowanie produkcyjne
    (nie środowisko `test`), bierze każdy bean `AllOrNothing` i przechodzi refleksją po jego grafie
    obiektów, aż do adapterów. Każdy adapter, na który trafi, musi być cofany z transakcją albo bez
    efektu, a wszystkie cofane mają wisieć na jednym `DataSource`. Polimorfizm nie przeszkadza, bo
    test widzi instancje: `CodeFactor` z prawdziwym `HttpSmsCodeChannel`. Lista sześciu dzisiejszych
    wyjątków żyje w tym teście i może tylko maleć.
  Wniosek na zapas: co może kiedyś przeciąć granicę serwisu, piszemy od razu jako sagę, bo saga
  działa w obu wdrożeniach, a `AllOrNothing` tylko w monolicie. Gdy powstanie okablowanie
  mikroserwisowe, test sam to wymusi.
- [ ] **S. [propozycja] Lekki kontener pod application: te same scenariusze jako monolit i jako
  mikroserwisy** (właściciel 27.11: „Mi chodziło o kontener gdzieś na poziomie pod aplikacją. I nie
  konkretnie jakiś Micronaut czy Spring, ale coś dużo lżejszego. … Jak mamy orchestration w
  offboardingu, to wtedy sprawa nie jest jasna, bo to jest kilka serwisów. … Chciałbym właśnie
  jeszcze pod aplikacją mieć to wszystko przetestowane. Albo dwojako podejść do tematu. Testować jak
  dla mikroserwisów i jak dla monolitu.”). Zastępuje test okablowania Micronauta z 9.R.
  Klocki są w `orchestration-test`: `FakeTransactions` to w praktyce jedna baza (każdy
  `InMemoryStore` i `InMemoryOutbox` się w niej zapisuje i cofa z nią), `InMemoryBroker` dostarcza
  dopiero po commicie. Brakuje tylko tego, co mówi, która część trzyma wiersze w której bazie.
  - **`Estate` w `orchestration-test`** (mechanizm, bez słownika portalu): `Estate.monolith()` daje
    jedną bazę wszystkim częściom, `Estate.microservices()` osobną bazę każdej i broker między
    nimi. `estate.database("memes")`, `estate.runner("memes")`. Bez refleksji i bez wiązania po
    typach: świat testu (jak `Portal` w `account-closure-2`) składa części ręcznie i pyta estate
    tylko o bazy.
  - **Strażnik w samych fałszywkach:** zapis do bazy A, kiedy A nie ma otwartej transakcji, a inna
    baza tego samego estate'u ma, to wyjątek `DistributedTransaction` z nazwami obu baz. W monolicie
    to ta sama baza, więc przechodzi; w mikroserwisach ten sam kod pada. Tak samo
    `estate.remote("sms")` dla wywołań sieciowych: wywołanie przy otwartej transakcji pada, i to
    już w zwykłym teście security, nie dopiero w produkcyjnym okablowaniu.
  - **Każdy scenariusz dwa razy:** testy offboardingu i `account-closure-2` parametryzowane po
    estate. `AllOrNothing` przez kilka części jest zielone w monolicie i czerwone w mikroserwisach;
    saga zielona w obu. Wybór kształtu scenariusza przestaje być deklaracją, wynika z testu.
  - **Koszt:** fałszywki części muszą cofać zmiany (`InMemoryStore` zamiast gołej mapy). W portalu
    są dziś uczestnikami tylko `FakeSagaStore` i `FakeFavourites`, reszta (`FakeMemeErasure`,
    `FakeCommentErasure`, `FakeCollectionRepository`, `FakeMemeRepository`, …) to gołe mapy; w
    security tak samo (9.H). Tego, że produkcyjny adapter zachowuje się inaczej niż jego fałszywka
    (SMS: fałszywka przechwytuje, adapter woła HTTP), estate nie zobaczy; to robota testu
    kontraktowego z 6.1.
  - **Stan 27.11 wieczorem („Koduj”):** nazwy `*Store` → `*Repository` i `InMemoryStore` →
    `InMemoryTable` (`94649206`); `Estate` z `DistributedTransaction` i dowodem `EstateTest`
    (`161d2870`); fałszywki security na tabelach (`2d5f2e7b`) i portalu (`7181110` w portalu); SMS
    przez outbox, `HttpSmsCodeChannel` skasowany (`ad54f45d`). Pięć magazynów MFA do bazy: commit
    `e466fc99` na gałęzi `worktree-agent-a6d621bdc2dcb63bc`, przejrzany i przeniesiony na `main` 28.11
    jako `27c1fa23`.
    Raport agenta: pełny `verify` na ostatnim kodzie nie skończył się przed commitem (puścić z
    głównego checkoutu, bo z worktree 3 testy paktów są pomijane). Znalazł i naprawił **błąd
    replay TOTP w produkcji**: `InMemorySpentTotpSteps` przyjmował ten sam krok dwa razy, więc
    jeden kod działał wielokrotnie przez swoje 30 s (`MfaHttpTest` na tym polegał, poprawiony).
    Skutki do decyzji: `infra-smoke.sh` padnie na kroku TOTP (loguje się kodem z tego samego
    kroku co potwierdzenie, musi poczekać na następny); token w `step_up_tickets` jest szyfrowany
    (`TotpSecretCipher`, ten sam klucz co seedy), nie hashowany, bo `ContinueStepUp` potrzebuje
    surowego; ticket, którego faktor usunięto w trakcie, przestaje istnieć.
    28.11: `infra-smoke.sh` czeka na następny krok TOTP między potwierdzeniem a logowaniem.
    Saga zamknięcia konta dwa razy (monolit / mikroserwisy) czeka: świat `portal-specs` cofa zmiany
    zrzutem całego świata (`UnitsOfWork`, pięć zakończeń transakcji, eksplorator wyścigów), a
    handlery zamknięcia uczestników biorą `UnitOfWork`, nie `Transactions` (to przejście z „Potem
    memes”). Pytanie do właściciela 28.11: najpierw uczestnicy na `Transactions`, potem `Estate` w
    `portal-specs`, czy od razu oba.
  - **28.11, dalej (właściciel: „przed warstwą application zasymulować architekturę oraz komunikację
    synchroniczną i asynchroniczną”; „musimy zasymulować dowolnego brokera … chuja nas obchodzi czy to
    Kafka czy Redis”; „Pisz co chcesz”):** `Estate.sharing(...)` i `Estate.everyArrangement(...)`
    (układy pośrednie, `e7f4364d`); `AnyBroker` z kontraktem `Delivery` × `Order` i złośliwym
    przeciwnikiem na ziarnie, `Estate.call` / `Link` dla wywołań synchronicznych (odmowa, zgubiona
    odpowiedź), odczyt z innej bazy w trakcie transakcji dozwolony (`28f12266`). Zamiast przepinać
    uczestników na `Transactions` świat testu daje każdemu `UnitOfWork` otwierający transakcję w jego
    bazie w estate; nowa specyfikacja sagi zamknięcia konta w `portal-specs` obok starego świata.
    Zrobione (portal `c4a4c25`, `b622ac7`): `ClosureUnderEveryArrangementTest` — prawdziwy router
    offboardingu i prawdziwi uczestnicy memes/comments/collections, każdy na swojej bazie, słowa przez
    outbox do `AnyBroker` na wdrożonych topicach; 15 podziałów × 2 kontrakty × 100 ziaren = 3000
    przebiegów, wszystkie dotrzymują obietnicy sagi. Kontrola: jedno `AllOrNothing` przez trzy części
    przechodzi tylko w 2 z 15 podziałów. Jeszcze nie symulowane: sweeper (timeouty, ponowienia,
    RESTORE), awarie bazy wokół commitu, dostawa co najwyżej raz.
    „Każdy scenariusz dwa razy” czeka na offboarding: świat `account-closure-2` nie otwiera dziś
    żadnej transakcji, więc dwa przebiegi niczego by nie odróżniły.
- ~~**Potem memes** (portal) według sekcji 3–7, razem z przejściem `UnitOfWork` → `Transactions` w
  `account-closure` i czterech uczestnikach portalu; libka `unit-of-work` znika (werdykt B).~~
  Zrobione 2026-12-05, zob. sekcja 10.
- Przy okazji: `portal/account-closure-2` nie kompilował się od 25.11 (po przenosinach portów);
  naprawione w `ed9754b` w portalu.

## 10. Każdy bounded context ma warstwę orchestration (2026-12-05)

Właściciel 05.12: „dawaj orchestrate na całość w shared i portal. Doprowadź do miejsca, gdzie każdy
bounded context ma warstwę orchestrate. Potem zbierzemy je wszystkie w jedno miejsce i będziemy
badać możliwości transakcji: local, distributed itd.”

| serwis | framework | silnik `Transactions` | scenariusze | commit |
| --- | --- | --- | --- | --- |
| `microservice-security` (shared) | Micronaut | `infrastructure-micronaut-transactions` | 35, sekcja 9 | 27.11 |
| `microservice-offboarding` | Helidon SE | `JdbcTransactions` | 3 `AllOrNothing` | portal `711f9b4` |
| `microservice-memes` | Spring Boot | `SpringTransactions` | 6 `AllOrNothing`, 8 `ReadOnly`, 3 `StepByStep` | portal `f70b117` |
| `microservice-comments` | Spring Boot | `SpringTransactions` | 3 `AllOrNothing`, 2 `ReadOnly`, 1 `StepByStep` | portal `bdaff6b` |
| `microservice-user-collections` | Helidon SE | `JdbcTransactions` | 2 `AllOrNothing`, 2 `ReadOnly` | portal `e1c30a2` |

W każdym: scenariusze tylko w `*-orchestration` (`ScenarioRulesTest`), zagnieżdżone `Input` i
nazwany `Result`, każdy `AllOrNothing` przechodzi `AllOrNothingContract` na jednej bazie w pamięci,
`*-application` to cienki most do jednego `OrchestrationRunner`, Enforcer
`framework-stays-in-infrastructure` (w serwisach Helidona z `io.helidon*` na liście; offboarding
dostał regułę tego samego dnia).

**Świadome wyjątki:**
- `microservice-email` zostaje BCE na Quarkusie bez warstwy orchestration (właściciel 05.12, po
  pytaniu, czy email ma w ogóle transakcje: „Pomiń, zostaje BCE”). Wysyła maile z kolejki i nie
  ma zapisu, który musiałby się zgadzać z czymś innym.
- Zaślepki w Pythonie (idp, sms, push, image) — poza zakresem.
- Biblioteki (`email`, `password`, `voting`, …) mają `domain`/`config`/`usecase` (sekcja 1, pkt 1);
  nie obsługują żądań, więc nie mają scenariuszy.

**Werdykt B domknięty:** `account-closure` (`AtomicClosureParticipant`) i kontrakt hopu
`meme-deletion` (`AtomicHopContractTest`) stoją na `Transactions`; uczestnicy memes/comments dostają
ten sam silnik, na którym chodzą ich scenariusze (listenery nie składają już `TransactionTemplate`);
świat `portal-specs` (`UnitsOfWork`, `ClosureEstate`) implementuje / podaje `Transactions`. Libka
`unit-of-work` usunięta z kernela.

**Na fazę transakcji (zebrać w jednym miejscu):**
- Uczestnicy sag nie są scenariuszami runnera: `AtomicClosureParticipant` i
  `CommentsDeletionParticipant` same otwierają transakcję na `Transactions`; dekoratory
  `TransactionalPurgeUserContent` (memes) i `PurgeUserComments`/`DeleteThread` (comments) zostają.
  Czy uczestnik ma być `AllOrNothing` (z `Inbox` przy redelivery z Kafki), czy zostać sagą — do
  rozstrzygnięcia razem z `Estate`.
- Konsumenci sagi i kaskady w collections (`PurgeCommandsConsumer`, `CascadeConsumer`) biorą pulę bez
  transakcji (jedna instrukcja na krok, bez outboxu).
- `PublishMeme` (memes): proces, który umrze między commitem claimu a commitem zapisu, zostawia claim
  bez mema (portal `microservice-memes/todo.md`).
- „Każdy scenariusz dwa razy” (9.S) — świat `account-closure-2` nadal nie otwiera transakcji.

---

# Dawny backlog przekrojowy (sprzed 2026-11-26)

Przywrócony spod nowego planu werdyktem A z sekcji 0; treść bez zmian, nagłówki o jeden poziom niżej.

Cross-project backlog. Per-project backlogs live in each repo's own `todo.md`.

### WYKONANE (2026-11-06) — jedno repozytorium na workspace: z 32 zostały 3

Werdykty właściciela z 2026-11-06: „Granice per workspace", potem „1. zachowaj, 2. archive,
3. prywatne! 4. kolejność dowolna" (historia, stare repo na GitHubie, widoczność gry, kolejność)
i „jak skończysz to usuń wszystkie branche poza main. Potem push".

- 29 repozytoriów weszło do swoich workspace'ów jako katalogi, pod tą samą ścieżką co na dysku,
  z pełną historią (`git subtree add`, po jednym commicie `Fold <katalog> in, with its history`):
  20 do `shared`, 6 do `portal`, 3 do `formula`. Liczba commitów: `shared` 1027, `portal` 603,
  `formula` 509.
- Dowód, że nic się nie zmieniło: dla każdego z 29 katalogów drzewo w scalonym repo jest
  identyczne z drzewem commita, z którego zostało wzięte; po podmianie `git status` czysty.
  Pełne buildy na scalonych repo: kernel 823 testy (1 pominięty: `DisplayNamesPactProviderTest`),
  portal 1098, gra 93 + paddock 20, zero błędów.
- Przed scaleniem do gałęzi roboczych weszły zaległe podbicia Dependabota z `main` (pom.xml w
  `infrastructure-spring-outbox`, `microservice-security`, `microservice-memes`,
  `microservice-comments`); po nich cztery pakty w portalu podają Pact 4.7.6.
- CI w korzeniu każdego workspace'u: zamiast 37 / 74 / 15 checkoutów jest jeden albo dwa (własne
  repo i `workspace-shared`), bez `REPO_PAT`. Z kernela wypadł nocny przebieg, który istniał tylko
  dlatego, że push do biblioteki nie uruchamiał tu niczego; z portalu `check-workflow-checkouts.sh`
  razem z listą, której pilnował.
- `estate/*.repos`: trzy workspace'y, zero sub-repozytoriów; `./estate.sh check` mówi
  „3 repositories". `CLAUDE.md` i trzy README opisują nowy układ.
- GitHub: wszędzie została tylko gałąź `main` (stan `RegisterRebuild` i `dev-env-ide` jest w niej);
  `workspace-formula` jest PRYWATNE, bo wchłonęło trzy prywatne repo gry; 29 starych repo
  zarchiwizowanych, z dopiskiem w opisie, dokąd się przeniosły (`gh repo unarchive` to cofa).
- Kopia zapasowa: wszystkie dawne katalogi `.git` (gałęzie, reflogi) leżą w
  `../.estate-backup-2026-11-06/` (165 MB). Do skasowania, gdy właściciel uzna.
- Historia pliku sprzed scalenia: `git blame` sam przechodzi przez commit `Fold …`; `git log`
  trzeba pytać o ścieżkę sprzed scalenia i z `--full-history`.

ZROBIONE 2026-11-07 („Rób całość"):
- [x] Zagnieżdżone `.github/` skasowane (25 workflowów, 12 `dependabot.yml`). Wpisy Mavena, npm,
      pip i Dockera są w `.github/dependabot.yml` korzenia `shared` i `portal`, z katalogiem jako
      prefiksem; PR-y popłynęły zaraz po pushu (po 30 w `shared` i `portal`). Wypadły wpisy `pip`
      dla `idp`, `push`, `sms`: tylko stdlib, nie ma manifestu.
- [x] `dependabot-auto-merge.yml` w korzeniu `shared` i `portal`, w wersji z kontrolą tożsamości z
      `microservice-security`. Część zagnieżdżonych kopii jej nie miała (mergowały po samej nazwie
      gałęzi), więc wersja utwardzona jest jedyną.
- [x] Do korzenia przeszło to, co sprawdzały tylko zagnieżdżone CI: świadkowie „pakty i testy
      bazodanowe naprawdę chodzą" (`shared`, `portal`), `npm run build` dla `security-ui`, job
      `python-image` w portalu. NIE przeszły kroki „spakowany serwis wstaje i odpowiada na sondy":
      serwisy podnoszą joby `e2e`, a to nie to samo (nikt nie pyta już o `offboardingListener`,
      `kafkaListeners` ani o port actuatora). Treść jest w historii, np. `git show
      45a52faf:microservice-security/.github/workflows/ci.yml`.
- [x] CI kernela zielone. `CredentialsFuseTest` nie miał nic wspólnego z JWT: każdy bezpiecznik jest
      `@Context`, kolejność ich budowy nie jest ustalona, a test nie ustawiał tokena metryk, więc na
      runnerze pierwszy strzelał `MetricsTokenFuse`. Każdy przypadek startuje teraz z kompletnej
      konfiguracji i zabiera dokładnie jedną rzecz.

ZOSTAŁO (po stronie właściciela, automat uprawnień Claude'a odmówił zapisów na GitHubie):
- [ ] PR-y `dependabot/github_actions/actions/setup-java-6` (#1) w `workspace-shared` i
      `workspace-portal`.
- [ ] Sekret `REPO_PAT` w trzech repo: nieużywany.
- [ ] Pięć martwych repo: `author-directory`, `meme-deletion`, `purge-rule`, `system-time`, `libs`.
      Dla `libs` werdykt to KASACJA; `gh` nie ma zakresu `delete_repo`.

ZOSTAJE ŚWIADOMIE:
- Gałęzie dawnych repo poza `main` są w archiwach na GitHubie, dopóki archiwów nikt nie skasuje:
  poza wymienionymi wyżej także `feature-packages` i `area-modules` w `microservice-memes`,
  `microservice-comments` i `microservice-user-collections`. Na laptopie w
  `~/git/.estate-backup-2026-11-07/` są dodatkowo gałęzie, których nie ma nigdzie indziej:
  `laptop-2026-04` (cztery repo) i `gemini-refactor` (`password`).

### WYKONANE (2026-11-05) — `libs` (artefakt `constraint`) skasowane z posiadłości

Właściciel skasował repo `libs`; `Outcome`/`Constraints` nie mają już ani jednego użytkownika.
Co je zastąpiło (idiom z `Register`: rekord + lista kodów + `if`, bez wspólnej abstrakcji):
- `envelope`: własny rekord `Envelope.Result<T>(value, errors, warnings)`; odmowa to kod w
  `errors()`, za duża polityka to kod w `warnings()`. Jedyny konsument: `EventsRouter` w
  `portal/microservice-offboarding`, przepisany na akcesory.
- `microservice-security`: `RequireRole.check` zwraca `List<RoleError>` (enum w `security-domain`),
  `_HasRoleConstraint` skasowany, `RoleGuard` czyta listę. Drut bez zmian (`403 NOT_AN_ADMIN`).
- zależność `constraint` wycięta z pomów `envelope`, `email`, `password`, `microservice-security`
  (root + system + infrastructure + application); `libs` wycięte z agregatora, `.gitignore`,
  `estate/shared.repos`, README, CLAUDE.md i z CI: workspace'ów shared/portal/formula oraz repo
  `password`, `microservice-security`, `microservice-offboarding`.
- NIE ruszane: dokumenty datowane (`docs/`, PRZEGLAD-*, `microservice-security/Documentation.md`).
- Słoik `constraint` wyjęty z `~/.m2`, żeby nic nie oparło się na nim po cichu; pełny build kernela
  i `offboarding` przeszły bez niego.
- Repo `jrobertgardzinski/libs` na GitHubie: werdykt właściciela to KASACJA („Repo do
  wyjebania", 2026-11-05). Kolejność ma znaczenie: workflowy przestały je checkoutować dopiero
  na gałęziach z tą zmianą (`RegisterRebuild` w kernelu i portalu, `dev-env-ide` w formule), a
  `origin/main` w `shared`, `password`, `email`, `microservice-security`, `portal`,
  `microservice-offboarding` i `formula` nadal buduje się z `libs`. Kasować po zmergowaniu.
- Przy okazji skasowane z dysku dwa osierocone klony w `shared/`: `author-directory/` i
  `purge-rule/` (od 2026-09-28 żyją w `portal/portal-libs`; oba były czyste, bez niewypchniętych
  commitów, a ich historia jest w całości w `portal-libs`).

### ~~TODO NR 1~~ WYKONANE (2026-07-15 wieczór) — REPO_PAT, zieleń CI i push zaległości

Domknięte za jednym zamachem, gdy właściciel znalazł chwilę:
- ODKRYCIE: właściciel MIAŁ już idealny token — classic PAT (`ghp_…`) w keyringu gh
  (to nim gh jest zalogowany; `gh auth token` go zwraca), pełny scope z `repo`,
  **BEZ daty ważności** (pułapka wygasania z tego wpisu — nieaktualna). Zero generowania.
- Sekret `REPO_PAT` nadpisany/założony w trzech workspace'ach jedną pętlą
  `gh secret set -b "$(gh auth token)"` (właściciel przez `!`; -b omija pułapkę
  pustego stdina, przez którą powstał pusty sekret portalu).
- Oba czerwone biegi przestrzelone i ZIELONE (portal 29192238144 — reactor+e2e,
  formula 29192238395).
- Dekret „wszystko lokalnie" zdjęty słowem „push": salwa 16 repo naraz (shared ×3,
  10 sub-repo sharedu, 4 portalu, formula-simulator ×25 commitów — czekały tam też
  zaległości sprzed sesji), wszędzie behind 0, zero konfliktów. CI sub-repo wystrzeliły
  po pushach — patrz świeże biegi.
- ZOSTAŁO WŁAŚCICIELOWI (2 komendy, wciąż nieodpalone):
  `git -C ~/Documents/git/shared remote set-url origin https://github.com/jrobertgardzinski/workspace-shared.git`
  (URL kłamie, push działa przez redirect) + `rm ~/Documents/git/security` (symlink).

--- Oryginalny wpis poniżej (historycznie) ---

### TODO NR 1 NASTĘPNEJ SESJI — domknąć REPO_PAT i zieleń CI nowych workspace'ów (2026-07-12)

Stan zastany (dokładny, nie zgaduj od nowa):
- `workspace-shared`: CI ZIELONE, sekret `REPO_PAT` jest (z 2026-07-07, przetrwał rename).
- `workspace-portal`: sekret `REPO_PAT` ISTNIEJE, ALE JEST **PUSTY** — pułapka! Sesyjny
  shell `!` nie jest interaktywny, `gh secret set` dostał pusty stdin i tak ustawił.
  `gh secret list` pokazuje go jak zdrowy. Trzeba NADPISAĆ.
- `workspace-formula`: sekretu brak w ogóle.
- Oba CI padają w 7 s na pierwszym cross-repo checkoutcie: `Input required and not
  supplied: token`.

Kroki:
1. WŁAŚCICIEL, we własnym terminalu (poza sesją Claude — tam gh pyta interaktywnie):
   `gh secret set REPO_PAT -R jrobertgardzinski/workspace-portal`
   `gh secret set REPO_PAT -R jrobertgardzinski/workspace-formula`
   (wartość = ten sam fine-grained PAT co na workspace-shared; Contents:read na
   wszystkie sub-repa. UWAGA: ma datę ważności — jak wygaśnie, staną trzy workspace'y.)
2. Przestrzelić biegi: `gh run rerun 29192238144 -R jrobertgardzinski/workspace-portal`
   i `gh run rerun 29192238395 -R jrobertgardzinski/workspace-formula`.
3. Sprawdzić zieleń obu (`gh run watch ... --exit-status`); e2e portalu (memes-ui przez
   ../../../shared) i formuły (paddock przez ../../shared) idą na świeżo przepiętych
   harnessach — jeśli coś padnie, to najpewniej tam.
4. Ogon przeprowadzki przy okazji: `git remote set-url origin
   https://github.com/jrobertgardzinski/workspace-shared.git` w `shared/`
   (push działa przez redirect, ale URL kłamie) + skasować symlink
   `Documents/git/security -> shared` (trzymał przy życiu sesję przeprowadzkową).

AKTUALIZACJA 2026-07-15 (werdykt właściciela: „na razie wszystko lokalnie w git"):
temat GitHuba ODROCZONY w całości — commity z 2026-07-15 (17 sztuk w 12 repach:
shared ×2, security ×2, email, memes ×3, comments ×2, password, voting, offline-jwt,
adjustable-clock, infrastructure-micronaut-clock, user-collections, offboarding)
czekają lokalnie, NIE pushować bez nowego dekretu. Rekomendacja na powrót tematu:
classic PAT bez daty ważności (fine-grained wygasa — stąd pułapka z todo) wgrany
jedną pętlą `gh secret set -b` do trzech workspace'ów; alternatywa dalej idąca:
upublicznić sub-repa → sekret znika w ogóle (klei się z go-live „portfolio").
Kroki 4 (remote set-url + symlink) próbowane w sesji — zablokowane przez klasyfikator
uprawnień; zostają dla właściciela (dwie komendy, 10 sekund).

### ~~OTWARTE~~ WYKONANE (2026-07-15) — sprzątanie pomów wg wzorca „czysty pom" (dyktando właściciela 2026-07-12/6)

**Trzej grzesznicy naprawieni (2026-07-15, commity lokalne, NIEWYPCHNIĘTE):**
1. memes `c3693ad` — rodzic wziął własne moduły (`${project.version}`) + cudze przypięcia
   (voting, offline-jwt, s3, pact junit5 ×2) do depMgmt; 11 wersji zdjętych z dzieci;
   `clean install` zielony (76 testów). frontend-maven-plugin w memes-ui zostaje
   (plugin specyficzny modułu — przymknięte oko).
2. microservice-security `a5fec9b` — grzeszników było 2, nie 5 (audyt przeszacował):
   tylko domain i config powtarzały wersję allure-maven; liście oczyszczone DO ZERA
   (wzorzec email: plugin żyje wyłącznie w pluginManagement rodzica, liść milczy).
3. password `69f0d55` — wersje argon2-jvm* z liścia do depMgmt hash-algorithms;
   verify zielony.

Pytanie „przy k" ROZSTRZYGNIĘTE praktyką wzorca: wspólny plugin rodziny = TYLKO
pluginManagement rodzica, dzieci nie wspominają go wcale (tak robi email — liście
nie mają żadnego śladu allure-maven, a `allure:report` i tak działa, bo Maven
rozwiązuje prefiks z pluginManagement bieżącego projektu).

--- Oryginalny audyt poniżej (historycznie) ---

### OTWARTE — sprzątanie pomów wg wzorca „czysty pom" (dyktando właściciela 2026-07-12/6)

**Wzorzec = `email/email-security/pom.xml`** (wklejony przez właściciela jako ideał):
rodzic rodziny trzyma `dependencyManagement` (swoje artefakty przez `${project.version}`,
cudze przypięte jawnie), dzieci deklarują zależności BEZ wersji, zero pluginów-fikołków
w liściach; pluginy wspólne rodziny na szczycie rodziny. **Przymknięte oko (jawnie):**
copy-paste bloków pluginów MIĘDZY rodzinami (agregatory nie są rodzicami — werdykt C1)
oraz pluginy specyficzne modułu (shade/micronaut/quarkus/frontend w liściu = realny
krok builda, nie fikołek).

Audyt (skan 31 pomów, 2026-07-12) — PRAWDZIWE odstępstwa:

1. **memes** (portal): rodzic MA depMgmt (BOM-y), ale bez własnych modułów —
   `memes-application` (memes-domain/tags/image z wersją), `memes-image` (memes-config),
   `memes-infrastructure` (memes-application + offline-jwt + junit5 z wersją) →
   dodać własne moduły + offline-jwt/junit5 do depMgmt rodzica, zdjąć wersje z dzieci.
2. **microservice-security** (shared): `allure-maven` Z WERSJĄ 2.17.0 zadeklarowany
   per liść (domain/config/system/application/infrastructure) → wersja do
   pluginManagement rodzica (albo cały plugin do <plugins> rodzica, skoro używają
   wszyscy); specyficzne pluginy infrastructure zostają.
3. **password/hash-algorithms**: liść `argon2` niesie wersje argon2-jvm* → do depMgmt
   rodzica podrodziny.

NIE odstępstwa (świadomie zostają): jednomodułowe repa (voting, offline-jwt,
comments, offboarding, collections, paddock, formula-simulator, adjustable-clock,
config, constraint, microservice-email) = WIERZCHOŁKI rodzin — wersje inline
dopuszczalne, własny depMgmt byłby ceremonią; aktywacje pluginów bez wersji
w dzieciach (spring-boot/surefire w memes) — wersja i tak z pluginManagement.

Do rozstrzygnięcia przy „k": czy wspólne pluginy rodziny (allure/surefire) wciągać
do <plugins> RODZICA (dzieci czyste do zera), czy zostawić aktywację per dziecko
z wersją w pluginManagement (bardziej jawnie, więcej linii).

### WERDYKT — dokumentacja żywa zamiast generatora UL (dyktando właściciela 2026-07-14)

Ubiquitous-Language generator (`build_glossary.py`, 640 linii + ręczne legendy `Nouns:/Verbs:`
w każdym .feature) — PORZUCONY kierunkowo. Zamiast interaktywnego site'u: mały zestaw płaskich,
wersjonowalnych dokumentów:
1. **Gherkin** — `build_features.py` → `docs/features.md` (NOWE 2026-07-14): katalog wszystkich
   .feature trzech workspace'ów (191 scenariuszy), tytuły+opisy+scenariusze, legendy glosariusza
   wycinane przy renderze; spec surface diffowalny w PR.
2. **Allure→markdown** — JUŻ BYŁO: `aggregate_allure.py` renderuje `allure-summary.md`
   (tabela wykonania + drzewo zachowań epic→feature→story + sekcja problemów).
3. **Javadoc** — `build_javadocs.sh` (NOWE 2026-07-14): `javadoc:javadoc` przez reaktory
   shared/portal/formula + wersjonowany indeks `docs/javadocs.md` (HTML w target/, gitignored —
   indeks jest mapą, nie kopią). Definicje glosariusza i tak były javadokami — znika pośrednik.
4. **C4** — `build_c4.py` zostaje (390 linii, działa); odświeżenie „potem może" (właściciel).

~~OGON DO DOMKNIĘCIA~~ DOMKNIĘTY (2026-07-15, dekret „rób co w planach, bez przerw"):
- kasacja `435fd2a` (shared): build_glossary.py + glossary-serve.sh + docs/glossary/
  (glossary.md skasowany RAZEM z resztą — historia gita go trzyma, gdyby żal);
  create-documentation.sh prowadzi teraz nową trójkę (allure/features/javadocs);
- legendy `Nouns:/Verbs:` zdjęte — audyt mówił o 8 repach, legendy REALNIE były w 4:
  security (17 plików ze specs/ + roles.feature), email (send-mail), memes (4), comments (1);
  config/collections/offboarding/paddock/formula NIGDY ich nie miały. Commity per repo
  (security `a70e332`, email `8f3d388`, memes `a03fa80`, comments `ffc95d8`).
  Dowód nieszkodliwości: regenerowany features.md różni się WYŁĄCZNIE datą (191 scenariuszy);
- CLAUDE.md / onboarding-guide / go-live przepięte z glosariusza na żywe dokumenty
  (onboarding-guide-legacy zostaje nietknięty — archiwum).

### OTWARTE — raportowanie Allure wg wzorca email/password (audyt CAŁEGO majątku 2026-07-13)

**Wzorzec = `email/pom.xml` i `password/pom.xml`** (bliźniacze; wskazane przez
właściciela jako przykład dla innych). Trzy składniki kanonu:
1. surefire w pluginManagement rodzica przekierowuje `allure.results.directory`
   (+ `jqwik.database`) pod `${project.build.directory}` → wyniki w
   `target/allure-results`, sprzątane przez `mvn clean`, widziane przez
   `aggregate_allure.py`;
2. `allure-maven` 2.17.0 w pluginManagement („allure reports everywhere") →
   `./mvnw allure:report` działa w każdym module;
3. silnik Allure przychodzi TRANZYTYWNIE ze starterów (`unit-test-starter` =
   allure-junit5 samorejestrujący się przez ServiceLoader; `bdd-test-starter` =
   allure-cucumber7-jvm) + wyjątki `io.qameta.allure:*` w dependency-analyzer.
Efekt u wzorca: KAŻDY moduł-liść (email-domain, email-security-config/-usecase,
password-domain, password-security-*, argon2, argon2-config) produkuje wyniki.

Audyt reszty jądra (shared) — od najlepszych:
- **microservice-security**: pełny kanon (redirect + allure-maven) ✓ — jedyny grzech
  to wersje per liść, już wytknięty w audycie pomów wyżej (pkt 2).
- **voting, offline-jwt**: wyniki są ✓, ale allure-junit5 zadeklarowany WPROST
  zamiast przez starter i brak `allure-maven` (raport per repo nie działa;
  agregat działa).
- **adjustable-clock, infrastructure-micronaut-clock**: redirect ✓, wyniki są ✓,
  brak `allure-maven`.
- **config — ODROCZONY (werdykt właściciela 2026-07-13: „nie pilnie")**: ma
  `bdd-test-starter` (allure-cucumber7-jvm NA classpath!) i 3 suity Cucumbera,
  ale runnery rejestrują tylko plugin `pretty` — zero wyników Allure, projekt
  niewidzialny w agregacie. Fix gdy przyjdzie pora: dopisać
  `io.qameta.allure.cucumber7jvm.AllureCucumber7Jvm` do PLUGIN_PROPERTY_NAME
  w 3 runnerach + redirect surefire jak u wzorca. BONUS-brud ~~tego repo~~
  NAPRAWIONY (2026-07-13, sprzątanie śledzonych śmieci w CZTERECH repach,
  commity lokalne): config `b9c40cf` (22 pliki target/ odśledzone — koniec
  fantomowych zmian inputFiles.lst po buildzie), password (2 pliki
  maven-status), email (zastały `.jqwik-database` w email-domain), idp
  (jedyne repo pythonowe BEZ .gitignore — dostało reguły sióstr sms/push
  + odśledzone .pyc). Zweryfikowane: `clean test` w config → status czysty.
- **constraint — poza skalą**: nie ma ŻADNYCH testów (samo `src/main`, zero
  starterów) — Allure to problem wtórny; najpierw testy. Uwaga siostrzana:
  `password/hash-algorithms` ma pusty `src/` (kod żyje w pod-modułach argon2*) —
  szkielet do skasowania albo zostawienia świadomie.

Portal (`../portal`):
- **memes**: redirect w pluginManagement RODZICA (dziedziczony przez 8 modułów —
  elegancko), wyniki w 5 modułach pod target/ ✓; deps wprost (nie starter), brak
  `allure-maven`.
- **comments**: redirect ✓, wyniki ✓; deps wprost, brak `allure-maven`.
- **user-collections — ~~GRZESZNIK #2~~ NAPRAWIONY (2026-07-13, commit
  `316e357`)**: dołożone allure-junit5 + allure-cucumber7-jvm (przez allure-bom
  2.29.0, konwencja comments), redirect surefire pod target/, plugin Allure
  w OBU suitach (Application + Http). `clean test` zielony, 82 pliki wyników.
- **offboarding — ~~GRZESZNIK #3~~ NAPRAWIONY (2026-07-13, commit `ec2034b`)**:
  jak wyżej (jedna suita). `clean test` zielony, 79 plików wyników. Commity
  lokalnie, NIEWYPCHNIĘTE.

Formula (`../formula`):
- **formula-simulator**: redirect ✓, allure-junit5+cucumber ✓, wyniki ✓.
- **paddock**: redirect ✓, allure-cucumber7-jvm ✓, wyniki ✓.
Gra jest CZYSTA — oba repa trzymają kanon (bez `allure-maven`, jak cały portal).

Python (poza zasięgiem kanonu — świadomie?): stuby idp/sms/push/image mają po
1 pliku testów, ale **race-sim ma 65 plików testów** i w agregacie nie istnieje
(aggregate_allure widzi tylko allure-results). Jeśli kiedyś ma być widoczny:
allure-pytest. Decyzja właściciela, nie dług.

~~voting/offline-jwt/zegary/portal (dociągnięcie `allure-maven`)~~ — ZROBIONE (2026-07-15,
commity lokalne): allure-maven 2.17.0 w 8 repach — voting `a294e23`, offline-jwt `4bfc1df`,
adjustable-clock `c320e21`, infrastructure-micronaut-clock `ff3c0c0`, comments `1798d09`,
user-collections `941059f`, offboarding `cb1b335` (liście inline — wierzchołki rodzin),
memes `3a68cee` (pluginManagement rodzica). Dowód: `allure:report` działa w voting.

Zostało: config (odroczony — werdykt „nie pilnie") → constraint (osobna rozmowa: co w ogóle
testować) → race-sim/allure-pytest (osobna decyzja) → push commitów `316e357`
(user-collections) i `ec2034b` (offboarding) + wszystkich z 2026-07-15 (dekret: na razie
wszystko lokalnie).

### ~~OTWARTE~~ WYKONANE (2026-07-12/5) — przeprowadzka: trzy workspace'y `shared/` + `portal/` + `formula/` (wariant C)

**Wykonane w całości tego samego dnia** („zacznij już robić"): katalogi przeniesione
(paddock DO GRY — werdykt /5), compose rozcięty (identity+observability w shared,
produkty przez `include:`, projekt przypięty do `security` = ciągłość wolumenów),
pom shared odchudzony (artifactId `workspace-shared`), portal dostał własny reaktor,
CI ×3 (portal/formula odtwarzają układ trzech katalogów w checkoutach), skrypty
`*-up` per produkt, `infra-smoke.sh` w shared (dowodzi CAŁEGO majątku), harnessy
e2e memes-ui/paddock przepięte na `../../../shared`, narzędzia (glossary/allure)
skanują trzy workspace'y. REGRESJA: shared+portal+formula+paddock zielone,
SMOKE PASS na obu światach naraz (jedna pułapka procesu: formula-up nakłada
dev-override otwierający port race-sima — przed smoke silnik musi wstać z bazowego
composa, inaczej A4 słusznie krzyczy). ZOSTAŁO (USER): sekret `REPO_PAT` w
workspace-portal i workspace-formula (private: formula-simulator, paddock) +
domknięcie własnych brudnych plików (README/build_c4/c4-architecture/deployment-plan/
onboarding-guide'y — wciąż opisują stary układ i starą przynależność paddocka).
Symlink kompatybilności `Documents/git/security -> shared` do skasowania po sesji.

--- Plan (wykonany) poniżej ---

**Werdykt:** katalogi per produkt, pełna czystość dwóch produktów. Właściciel wybrał
wariant C z trzech przedstawionych: każdy katalog = osobne małe repo workspace
z własnym pomem/compose/skryptami (odrzucone: A — grupy wewnątrz jednego workspace'u,
B — katalogi-siostry z pomem sięgającym przez `../`). Ryzyko ocenione wspólnie jako
niskie: operacja czysto lokalna + podział JEDNEGO repo (workspace), zero zmian nazw
repo dzieci/artifactId/pakietów; odwracalna do momentu podziału repo workspace.

Docelowo:

```
Documents/git/
├── shared/    ← repo workspace-shared (WSPÓLNE JĄDRO: tożsamość + biblioteki)
│   pom reaktora + microservice-security, offline-jwt, email, password, voting,
│   config, constraint, adjustable-clock, infrastructure-micronaut-clock,
│   test-starter, microservice-idp (stub tożsamości — służy obu produktom)
│   + docker-compose.identity.yml (security+postgres+mailpit+email-serwis+idp)
│   + narzędzia przekrojowe: aggregate_allure, build_glossary, build_c4 (skanują
│     rodzeństwo przez ../ — świadomy wyjątek, narzędzia dev-only)
├── portal/    ← repo workspace-portal (PRODUKT 1)
│   pom reaktora + memes, comments, user-collections, offboarding,
│   microservice-email?, sms, push, image + compose portalu (include: identity)
│   + infra-smoke.sh (dowodzi przepływów portal+tożsamość) + memes-up.sh
└── formula/   ← repo workspace-formula (PRODUKT 2)
    formula-simulator (z race-sim) + microservice-paddock (hub gry — werdykt
    2026-07-12/5: paddock NALEŻY DO GRY, poprawka wczorajszego „hub portalu";
    użytkownicy=gracze, infra ciągnie stan z instancji gry) + formula-up.sh
    (rozważyć dołożenie paddocka do startu) + compose gry (include: identity)
```

Kolejność budowy: `shared` → `~/.m2` → `portal`/`formula` (sprzężenie produktów przez
artefakty Mavena i uruchomione serwisy — NIE przez układ źródeł; tak jest już dziś).

Etapy:

0. **Warunek wstępny**: właściciel domyka trwającą robotę w workspace (README, build_c4,
   docs/c4-architecture, deployment-plan, przewodniki→onboarding — dziś niezacommitowane).
1. **Podział repo workspace `security`**: rename na GitHubie `security`→`workspace-shared`
   (historia skryptów/doków zostaje tu) + `gh repo create workspace-portal`,
   `workspace-formula`; rozdzielić pliki wg przynależności (pom, compose, skrypty,
   docs/, todo.md → sekcje per produkt).
2. **`mv` katalogów dzieci** do shared/portal/formula (osobne .gity — bezbolesne).
3. **Reaktory**: pom shared (biblioteki+security), pom portalu (serwisy; zależności
   z ~/.m2), formula bez reaktora (jak dziś, standalone verify).
4. **Compose**: stack tożsamości definiowany RAZ w shared (`include:` composa v2.20+
   w portal/formula) — koniec z jednym 25-kB composem na wszystko.
5. **CI**: trzy workflow'y (shared: build+install; portal: checkout shared+portal,
   build po instalacji shared; formula: jak dziś + checkout offline-jwt).
6. **Dokumentacja i ścieżki**: README per workspace, CLAUDE.md ×3 (agregatorowy
   dzielony), maven-cheatsheet zostaje w shared; pamięć sesji Claude przenieść pod
   nowy klucz ścieżki formula-simulatora.
7. **Regresja**: shared install → portal install → formula verify → smoke → CI ×3
   zielone. Rollback do etapu 1 włącznie: `mv` z powrotem + checkout.

Decyzje w trakcie (zapisać werdykty): dom `microservice-email` (serwis pocztowy —
używany przez tożsamość do maili weryfikacyjnych → kandydat do shared zamiast
portalu); domy stubów sms/push/image (portal?); los starego `docker-compose.dev.yml`.

### ~~OTWARTE~~ ODPUSZCZONE (2026-07-12/3) — wielki rename: taksonomia `lib-*`/`util-*`

**Werdykt końcowy właściciela:** „jest ryzyko, że zrobimy większy bałagan niż jest —
odpuśćmy". Z całego planu WYKONANO tylko etap 1 (`system`→`usecase` w libkach:
`email-security-usecase`, `password-security-usecase` + konsumenci w microservice-security).
Reszta (prefiksy katalogów/repo/artifactId, pakiety util) — świadomie zaniechana; taksonomia
lib/util zostaje jako mapa mentalna, nie jako nazwy. Plan poniżej zostaje na wypadek
powrotu tematu.

--- Plan historyczny (nie wykonywać bez nowego dekretu) ---

**Werdykt (uchylony):** prefiksy rodzin w PEŁNEJ głębokości — katalog + nazwa repo na GitHubie +
artifactId + finalnie pakiety. Reguła granicy: **util** = przeszedłby test „Maven Central
dla obcych" (generyczne, zero kontekstu projektu); **lib** = niesie decyzje domenowe.
`offline-jwt` = lib DECYZJĄ właściciela (koduje kontrakt tożsamości dwóch produktów,
mimo generycznego brzmienia). `test-starter` BEZ prefiksu (nazwa mówi wszystko).

| po staremu | po nowemu | uwagi |
|---|---|---|
| `email` | `lib-email` | znika kolizja z `microservice-email` |
| `password` | `lib-password` | |
| `voting` | `lib-voting` | |
| `offline-jwt` | `lib-offline-jwt` | konsument także formula-simulator (OSOBNY produkt!) |
| `config` | `util-config` | |
| `constraint` | `util-constraint` | UWAGA: na GitHubie żyje w repo **`libs`** — rename repo `libs`→`util-constraint` |
| `adjustable-clock` | `util-adjustable-clock` | |

Etapy (kolejność wg promienia rażenia; każdy etap = commity per repo, reactor zielony na końcu etapu):

1. **`system` → `usecase` TYLKO w lib-\*** (werdykt właściciela 2026-07-12/2:
   `security-system` w microservice-security ZOSTAJE) — niezależne od prefiksów,
   zrobić NAJPIERW:
   - `email`: `email-security-system` → `email-security-usecase` (tylko moduł/artifactId —
     pakiety nie mają segmentu `system`).
   - `password`: `password-security-system` → `password-security-usecase` (jw.).
   - Konsekwencja przyjęta świadomie: kolizja znaczeniowa `security-system` vs
     `system-test-starter` zostaje w microservice-security.
2. **`util-*`** (mniejszy promień): `config`, `constraint`, `adjustable-clock` —
   `gh repo rename` (redirecty zostają, ale poprawić `repository:` w CI), artifactId
   top-level poma; konsumenci pomów: `microservice-security` (wszystkie trzy),
   `infrastructure-micronaut-clock` (adjustable-clock); grep repo-wide przed zmianą
   (lekcja: implementatorów/konsumentów szukać w CAŁYM workspace).
3. **`lib-*`** (największy promień): `email`, `password`, `voting`, `offline-jwt` —
   konsumenci pomów: `microservice-security`, `microservice-memes` (voting+offline-jwt),
   `microservice-comments` (voting+offline-jwt), `microservice-paddock`,
   `microservice-user-collections`, **`formula-simulator`** (offline-jwt; osobny produkt —
   osobny commit). CI sub-repo z checkoutem lib-repos do poprawy (`repository:` + `path:`):
   security, memes, comments, paddock, user-collections.
4. **Workspace jednym zamachem** (tu dopiero `mv` katalogów lokalnych, żeby ścieżki
   zmieniły się razem z plikami, które na nie patrzą): pom agregatora (`<module>`),
   `.gitignore` (lista katalogów dzieci), `.github/workflows/ci.yml` (OBA joby:
   `repository:`+`path:`), `README.md` (tabela modułów), `CLAUDE.md`,
   `-pl offline-jwt` w `infra-up.sh`/`formula-up.sh`, `build_c4.py`/`build_glossary.py`/
   `aggregate_allure.py` (grep list modułów), `formula-simulator/CLAUDE.md`+workspace docs.
5. **Pakiety** (finał, per repo): `com.jrobertgardzinski.config` → `util.config`,
   `...clock` → `util.clock` — wyrównanie do już istniejącego `util.constraint`;
   pakiety lib-ów BEZ zmian (lib = kategoria domyślna: `email`, `password`, `voting`,
   `offlinejwt` zostają).
6. **Regresja pełna**: wyczyścić stare artefakty z `~/.m2/repository/com/jrobertgardzinski`
   (stary artifactId w cache potrafi maskować niedokończony rename!), potem
   `./mvnw clean install` + `./mvnw -f formula-simulator/pom.xml clean verify` +
   `infra-smoke.sh` + zielone CI KAŻDEGO ruszonego repo (REPO_PAT — sprawdzić ważność).

Decyzje do podjęcia w trakcie (zapisać werdykty tutaj):
- `infrastructure-micronaut-clock` — `util-`? (test „Maven Central" przechodzi) czy zostaje
  (nazwa już samoopisowa, prefiks wydłuża do granic czytelności)?
- artifactId dzieci — rekomendacja: BEZ prefiksu (`email-domain` zostaje `email-domain`;
  prefiks tylko na top-level pomie), do potwierdzenia przez właściciela;
- pakty — ścieżki używają nazw serwisów, nie libów; zweryfikować grep-em przed etapem 3.

Odłożona świadomie (nie „bałagan", tylko decyzja): dalsza rozbiórka korzenia workspace
(artefakty `brochure-*` won/do `docs/`, skrypty do `scripts/`) — osobne zadanie, czeka na „k".

### ~~OTWARTE~~ ZROBIONE (2026-07-11/2) — saga wyprowadzona do `microservice-offboarding` (opcja D usera)

Właściciel wybrał mocniejszą drogę niż A/B poniżej: **orkiestracja sagi wyprowadzona do NOWEGO
serwisu portalu `microservice-offboarding`** (Helidon SE, bliźniak collections; process manager).
Nowy przepływ: security ogłasza FAKT `ACCOUNT_DELETION_REQUESTED` (`security-events`, outbox,
polityka wizarda jako nieprzezroczysta mapa) → offboarding otwiera sagę (dedup po `id` faktu),
komenduje `PURGE_USER_CONTENT` (kształt BEZ ZMIAN — pakty uczestników przeszły bez modyfikacji
payloadów), zbiera potwierdzenia (WIERSZE, nie kolumny; uczestnicy = env
`OFFBOARDING_PARTICIPANTS`) i ogłasza JEDEN werdykt na `offboarding-events`:
`PORTAL_CONTENT_PURGED` / `PORTAL_PURGE_FAILED` (timeout 2 min). Security: V17 zrzuca kolumny
uczestników, `PurgeChoices` = generyczna mapa, listener werdyktów zamiast trzech topiców,
własna siatka bezpieczeństwa 5 min, tryb `account-deletion.await-portal-purge=false`
(czysta tożsamość = kasacja od razu — scenariusz „security+gra" działa). Kontrakty: 6 nowych
paktów (fakt: offboarding←security ×2; werdykty: security←offboarding ×2; komendy: 3 uczestników
→offboarding; potwierdzenia: offboarding←3), wszystkie zweryfikowane na realnym kodzie obu stron.
Testy: offboarding 34/34 (7 scenariuszy Gherkina, prawo ADR 0006, JDBC, pakty), security pełna
suita zielona. Compose: serwis+postgres+healthcheck+OTel+Prometheus (:8094). ZOSTAŁO przy
pierwszym pushu (USER): `gh repo create microservice-offboarding` + push (CI uczestników
i workspace już checkoutują to repo).

--- Oryginalna diagnoza i drogi A/B poniżej (historycznie) ---

### ~~OTWARTE~~ SKONSUMOWANE PRZEZ WYPROWADZKĘ SAGI (stwierdzone 2026-07-19) — saga usuwania konta vs reużywalność security (właściciel 2026-07-11)

WERYFIKACJA 2026-07-19: wszystkie trzy złamania reużywalności z diagnozy niżej ZNIKŁY
wraz z opcją D (saga → microservice-offboarding, wpis wyżej): (1) uczestnicy sagi są
KONFIGURACJĄ offboardingu (`BeginOffboarding(store, participants)`, pusta lista =
domknięcie od razu — dokładnie mechanizm z drogi A, tyle że we właściwym serwisie);
(2) `PurgeChoices` w security to generyczna mapa {oś→reguła}, zero portalowych nazw
w domenie tożsamości; (3) wdrożenie „security + sama gra" działa: flaga
`account-deletion.await-portal-purge=false` kasuje konto od razu, bez czekania na
nikogo. Javadoc orchestratora też wyrównany (mówi o JEDNYM wyniku portalu, nie
o trzech potwierdzeniach). Nic do zrobienia — wpis zostaje jako kronika diagnozy.

--- Oryginalny wpis poniżej (historycznie) ---


Pytanie właściciela: „czy to security kieruje sagą?! zależało mi na reużywalności".
DIAGNOZA (fakty z kodu i paktów): TAK — security ORKIESTRUJE (AccountDeletionOrchestrator:
outbox+lock+timeout 2m+kompensacja — mechanicznie wzorowo), ALE reużywalność złamana
w trzech miejscach: (1) PurgeConfirmationsListener ma NA SZTYWNO trzech uczestników
(topici memes/comments/usercollections-events; domyka po KOMPLECIE trzech potwierdzeń);
(2) DOMENA security zna osie treści portalu imiennie (`PurgeChoices.memesRule()/
commentsRule()` — cudza domena w VO tożsamości); (3) konsekwencja praktyczna:
wdrożenie „security + sama GRA F1" (kanoniczny scenariusz dwóch produktów!) NIE UMIE
usunąć konta — każda saga kończy się timeoutem i kompensacją, bo nikt nie wyśle
potwierdzeń. Drobiazg przy okazji: Javadoc orchestratora mówi „memes confirmation
drives completePurge", a listener czeka na trzech — do wyrównania przy naprawie.

DROGI (dekret właściciela):
- **A (rekomendowana): uczestnicy sagi = KONFIGURACJA** — `account-deletion.participants`
  jako framework-free rekord w security-config (konwencja projektu); listener/orchestrator
  czekają na ZADEKLAROWANYCH; pusta lista = domknięcie od razu (czysta tożsamość);
  `PurgeChoices` z nazwanych pól na generyczną mapę {participant→rule} (kontrakt komendy
  rozszerzyć ADDYTYWNIE — pakty konsumentów bez zmian, stare pola zostają aliasami).
  Zachowuje orkiestrację, domknięcie i pakty; przywraca pełną reużywalność.
- **B: choreografia** — security publikuje FAKT (AccountDeleted), nie zna nikogo;
  treściowi sprzątają eventualnie. Maksymalna czystość, ale znika twarde „posprzątano
  zanim konto znikło" i pożegnalny mail traci gwarancję. Nie polecam przy obecnych
  oczekiwaniach (raportowalność sprzątania).
Kaliber: osobna skupiona sesja w microservice-security (protokół+domena+testy+pakty).

### Rozstrzygnięte

- **Null safety w domenie** — DECYZJA: domena NIE broni się przed `null`, infra
  (warstwa application) pilnuje, żeby null nie dotarł do domeny. Czytelny kod
  kosztem wrażliwości domeny na null. Spisane jako
  [ADR 0001](docs/adr/0001-no-null-guards-in-value-objects.md) (2026-07-01).
  - Follow-up (drobny) — ZROBIONE (2026-07-01): audyt VO w `security-domain`.
    `IpAddress` już nie miał `requireNonNull`; usunięto guardy `null` z
    `AbstractToken` (blank check zostaje) i `AbstractTokenExpiration`. Reszta VO
    czysta. `security-{domain,config,system}` build zielony, 24 testy jedn. OK.
- **Ujednolicenie testów w Allure** — ZAMKNIĘTE jako przedawnione; format
  dopieszczony na tyle, na ile się dało (password policy jako wzorzec).
- **Topologia gita (C1)** — OSOBNE REPA PER LIB. Workspace `security` = tylko
  agregator (pom + skrypty, dzieci gitignorowane). Do rozważenia kiedyś: monorepo
  tylko dla common libs (test-starter, adjustable-clock itp.), nie dla całości.

### Rozstrzygnięte (cd.)

- **Ujednolicić autora commitów (C2)** — ZROBIONE (2026-07-01). Rewrite historii
  (`git filter-branch`, autor+committer → kanon `Robert Gardziński
  <jrobertgardzinski@gmail.com>`, w tym web-UI committer `GitHub`) + force-push
  we wszystkich 6 sub-repo. Zweryfikowane na remote: wszystkie **lokalne**
  gałęzie kanoniczne i w sync (main + feature/mfa wszędzie; ms-security też
  development/interactive-documentation/restructure/simplify-modules/smarter-factory).
  Global `git config user.*` OK. Zapas starych SHA w scratchpadzie sesji.
  - Follow-up (opcjonalny): gałęzie **tylko-remote** poza rewritem —
    `password:gemini-refactor`, `microservice-security:overnight/todo-cleanup`
    oraz omyłkowa gałąź `origin` na kilku remote (kandydat do skasowania).

### Przegląd „co wytknąłby Sam Newman" (2026-07-10) — wykonane + follow-upy

Przegląd architektury mikroserwisowej całego stacku (poza formula). Fundamenty ocenione
dobrze (outbox, saga z potwierdzeniami, DLQ+redrive, dedup, DB-per-service, timeouts,
degradacja, cid przez HTTP i Kafkę, 3 sygnały observability). Cztery luki strukturalne —
stan:

- ~~**Testy kontraktowe (CDC)**~~ — ZROBIONE (2026-07-10), [ADR 0003](docs/adr/0003-file-based-consumer-driven-contracts.md):
  Pact w trybie plikowym, bez brokera — workspace zastępuje brokera. Konsumenci deklarują
  TYLKO pola, które czytają (pakt commitowany w `pacts/` repo konsumenta), producent
  (security) weryfikuje pakty na REALNYM kodzie producenta (`SecurityEventPacts` +
  4 klasy `*PactProviderTest`; sibling nie istnieje → skip, nie fail). Pokryte:
  `mail-requests` (email ← security, 6 kształtów maili) i `content-commands`
  (memes/comments/user-collections ← security, komenda purge ± policy).
- ~~**Wersjonowanie eventów**~~ — ZROBIONE (2026-07-10), [ADR 0004](docs/adr/0004-event-envelope-versioning.md):
  każda koperta niesie `"version": 1`; w ramach wersji zmiany TYLKO addytywne, konsumenci
  to tolerant readers; zmiana łamiąca = bump + expand/contract. Producenci: outbox
  notifiers + orchestrator (security), potwierdzenia purge (memes/comments/collections).
- ~~**CI per repo (independent deployability)**~~ — ZROBIONE (2026-07-10): własne `ci.yml`
  dostały security (checkout+install libek w kolejności zależności, checkout konsumentów →
  weryfikacja paktów biegnie też u producenta), memes i comments (najpierw voting),
  user-collections (self-contained) oraz idp/sms/push/image (unittest). Wcześniej miały
  tylko email i paddock. UWAGA: workflowy wchodzą w życie po pushu sub-repo.
- ~~**Healthchecki w compose**~~ — ZROBIONE (2026-07-10): sondy TCP (bash `/dev/tcp` /
  python socket — obrazy temurin/python nie mają curla) na 10 serwisach + healthcheck
  Kafki jej własnym skryptem; zależni czekają na `service_healthy` zamiast ścigać się
  ze startem security/kafki/sms/push.
- Niespójność stylów integracji z email (outbox/Kafka vs sync fan-out paddocka) —
  UDOKUMENTOWANA jako decyzja z kryterium wejścia: [ADR 0005](docs/adr/0005-two-integration-styles-on-purpose.md).

Follow-upy (otwarte, ~malejąca wartość):

1. ~~**Pakty w drugą stronę (potwierdzenia sagi)**~~ — ZROBIONE (2026-07-10/2): security
   jako KONSUMENT deklaruje w 3 paktach co czyta z `USER_CONTENT_PURGED` (type+email;
   uczestnik = topic); providery weryfikują na realnym kodzie BEZ refaktoru — memes/comments
   przez capture z mocka KafkaTemplate, collections przez czysty `handle()`. Obie strony
   sagi przypięte kontraktem; CI uczestników przeszło na układ workspace'owy (checkout
   security po pakty).
2. ~~**Kontrakty HTTP**~~ — ZROBIONE (2026-07-10/3). Kluczowa obserwacja: po konwergencji
   do libki prawdziwym konsumentem JWKS jest `offline-jwt` — JEDEN pakt HTTP w repo libki
   (kty/crv/kid/x, dowiedziony realnym fetcherem + tokenem podpisanym stałym kluczem
   testowym), weryfikowany przez security na realnym kontrolerze. Kształt samego JWT
   pilnuje mocniejsza domykająca pętla `OfflineLibraryRoundTripTest` w security: REALNY
   token z /authenticate weryfikowany REALNĄ libką o realny JWKS. Introspekcja `/me`:
   pakt HTTP memes (email/roles/mfaCompliant na 200 + 401 dla obcego tokenu; osobny
   katalog `pacts-http/` — plik V3 nie miesza message i request/response), weryfikacja
   u producenta z provider state (register→verify→authenticate; placeholder bearer
   podmieniany na realny token w test template — idiom JUnit5, nie @TargetRequestFilter).
3. ~~**OfflineJwt jako wspólna libka?**~~ — DECYZJA USERA (2026-07-10): libka. ZROBIONE
   (2026-07-10/2): nowe repo `offline-jwt` (`OfflineJwtVerifier` + `VerifiedToken`,
   jedyna zależność: jackson-databind; scalona suita testów pięciu kopii). Kopii było
   PIĘĆ (memes też), nie cztery — i konwergencja złapała REALNY dryf: offline'owy gate
   memes zgubił MFA floor, który introspekcyjny gate egzekwuje (moderator bez MFA
   zachowywał MODERATOR offline). Naprawione przez przejście na libkę + test regresyjny.
   Serwisy trzymają swoje polityki (Caller.withMfaFloor zostaje lokalnie).
4. ~~**CORS collections (brak UI)**~~ — ZROBIONE (2026-07-10/3, zlecenie usera „prostacja
   UI w react native"): `collections-ui` w repo user-collections — komponenty React
   Native (react-native-web + Vite; web celowo, bo natywna apka RN nie podlega CORS),
   sign-in przez security, lista/zapis/usuwanie ulubionych. Własny origin :8093 (nginx
   w compose) ⇒ przeglądarka woła security i collections CROSS-origin: ręczny
   `CorsFilter` w Helidonie (allowlista z `COLLECTIONS_ALLOWED_ORIGINS`, preflight 204
   przed routingiem, obcy origin bez echa; 3 testy), origins 8093+5173 dorzucone do
   CORS security. Smoke sprawdza stronę + preflighty obu krawędzi.
5. ~~**Pełna integracja z galerią**~~ — ZROBIONE (2026-07-10/4, doprecyzowanie usera):
   gwiazdka na kafelkach galerii zapisuje/zdejmuje ulubione wprost z przeglądarki
   (cross-origin do collections), ściana „Favourites" hydratuje refy; ref przeżywa mema
   z założenia — kafelek „unavailable" (cache-busting URL miniatury). Degradacja cicha:
   collections leży → brak gwiazdek, ściana działa. 3 scenariusze Playwright w e2e galerii
   (harness dostał collections na :8192); przy okazji naprawiony fałszywy pozytyw seedów —
   memes DEDUPLIKUJE identyczne bajty, e2e uploaduje teraz unikalne PNG.

### Otwarte zadania (2026-07-06 — po domknięciu OAuth USERINFO + całego MFA A–G)

Kolejność ~malejącej wartości. Zamknięte 2026-07-06 (szczegóły: microservice-security/todo.md
+ git log): OAuth Facebook/GitHub/GitLab (`identity-source` ID_TOKEN/USERINFO, `GET
/oauth/providers` → dynamiczne przyciski, provider = `OauthProviderSettings` w warstwie config,
przepisy w docs/oauth-providers.md); recovery codes jako czynnik ALTERNATYWNY (V13, batch
pokazany raz, konsumpcja atomowa w `MfaChain.verify` — sign-in i step-up za darmo); faza G
(mfa.feature przez realny UI, 22/22 e2e; znalazła i naprawiła martwą gałąź MFA w signIn/
submitFactor — fetch `r.ok` true dla 202). **Temat MFA zamknięty w całości.**

0. **formula-simulator: wielki plan rozbudowy (ZMIANA PLANÓW 2026-07-07 — aktywny temat)** —
   plan spisany w `formula-simulator/docs/expansion-plan.md`: ery jako dane (EraPack w
   RegulationSet), fizyka jazdy per era i podzespół (silnik/turbolag+ERS, skrzynia, hamulce
   z temperaturą i fade, opony crossply/radial, aero mech+aero-split, elektronika TC/ABS/LC,
   masa/paliwo/tankowanie, bezpieczeństwo), katalog 6 er, fazy F0–F9, trzy tory pracy.
   Realizacja w sub-repo formula-simulator (jego todo.md wskazuje plan). user-collections
   (pkt 1) schodzi na drugi plan do odwołania.
1. ~~**microservice-user-collections**~~ — ZROBIONE I ZWERYFIKOWANE LIVE (2026-07-07): szósty smak
   **Helidon 4 SE na virtual threads**. 7 plasterków, commit na plaster: domena+use case'y
   (opaque `ItemRef`, idempotentne save/remove/list/purge, spec-first Gherkin), Postgres+Flyway/H2
   (jeden adapter, idempotent przez unique 23505), brama HTTP + offline-JWT (bliźniak
   comments/memes/formula) — **ten sam feature prowadzony przez DWA wejścia** (aplikacja + czarna
   skrzynka HTTP, jak security), konsument sagi (Kafka, cid w nagłówku), **trzeci uczestnik sagi
   w security** (V15 `collections_purged`, topic `usercollections-events`, listener), compose+
   własny Postgres+OTel+Prometheus, smoke rozszerzony. **`./infra-smoke.sh` PASS** — „collections
   cleared" w sadze usuwania konta (leaver zapisał ulubione → usunięcie → kolekcja pusta). 26
   testów w repo + 77 security zielone. ZOSTAŁO (opc.): CORS (brak UI), cid w logach Helidona
   (JUL/MDC), traceparent w outboxie żeby saga linkowała się w jeden trace (wspólne z pkt 5).
   --- Oryginalny opis granicy poniżej ---
   **microservice-user-collections (DECYZJA 2026-07-07: wydzielamy)** — generyczne kolekcje
   referencji użytkownika (ulubione memy, zapisane komentarze, kiedyś watch/paddock).
   Kształt granicy: element = opaque ref `(itemType, itemId)`; serwis NIE interpretuje
   treści (zero synchronicznych wołań przy zapisie), brak inwariantów dzielonych z domeną
   źródłową — to jest test wejścia dla każdego nowego typu. Hydracja szczegółów po stronie
   UI (skasowany item = „niedostępny"), sprzątanie przez event `UserDeleted` (outbox/Kafka),
   auth = offline JWT jak w memes/comments. NIE wchodzą: preferencje MFA (inwarianty
   security), motyw/język/zgody (nie są referencjami — ewentualny osobny profil kiedyś).
   Odrzucona alternatywa: favourites w memes + saved w comments (prostsza, transakcyjnie
   spójna, ale rozmywa konteksty treści i duplikuje wzorzec per serwis).
   **UWAGA — SAGA (obowiązkowe przy budowie):** user-collections to trzeci uczestnik sagi
   usuwania konta (dziś: memes + comments). `AccountDeletionOrchestrator` w security kończy
   usuwanie dopiero po potwierdzeniach WSZYSTKICH uczestników — trzeba dodać trzecie
   oczekiwane potwierdzenie (nowy topic `usercollections-events`, uczestnik w `SagaParticipants`
   / tabeli saga_participants). To jednak uczestnik PROSTY: kasuje wszystkie referencje usera
   wholesale (nie parsuje `PurgeRule` — refy są opaque, bez DELETE/ANONYMIZE/KEEP), więc NIE
   jest to „trzeci konsument PurgeRule" i nie wyzwala ekstrakcji wspólnej libki.
   **2026-09-24: to zdanie dalej jest prawdziwe, a libka i tak powstała (`shared/purge-rule`).**
   Wyzwalaczem nie był trzeci konsument, tylko trzecia i czwarta PISOWNIA gramatyki w regeksach
   uczestników sagi — patrz microservice-comments/todo.md. Collections do dziś jej nie zna i nie
   powinno. Bez tej zmiany
   saga albo nigdy się nie domknie (czeka na uczestnika, który nie odpowiada), albo kolekcje
   usuniętego usera osierocą się.
2. **Observability (zlecone 2026-07-07: „Grafana itd.")** — ETAP 1 ZROBIONY tej samej
   sesji: `observability/` + kontenery prometheus/grafana/cadvisor/node-exporter w compose
   (Grafana :3000 anonimowo, provisioned datasource + dashboard „Stack — kontenery";
   Prometheus :9090; metryki wszystkich kontenerów bez zmiany linijki w serwisach), wpięte
   w infra-up/infra-smoke, zweryfikowane live (3 targety UP, 6+ kontenerów z metrykami).
   ETAP 2 W TOKU (2026-07-07 później): security (micrometer, `/prometheus`), race-sim
   (stdlib `/metrics`: requesty/aktywne jazdy/uptime), email (quarkus-micrometer,
   `/q/metrics`), memes i comments (actuator, `/actuator/prometheus`) — 8/8 targetów UP.
   Przy okazji: zastany bug memes z sesji MinIO (S3ObjectStore: dwa konstruktory bez
   @Autowired = śmierć na starcie przy blob-store=s3) naprawiony w sub-repo; race-sim
   Dockerfile nadgonił F0 (obraz bez eras/ padał) i wozi teraz viewer+bolid (drive-ui
   działa Z KONTENERA, ten sam URL). ETAP 2 DOMKNIĘTY (jeszcze później tej sesji):
   paddock (ręczny /metrics jako slice, licznik per route + JVM) i formula backend (JDK,
   ręczny /metrics) — **10/10 targetów UP**. ETAP 3 (traceability) ZROBIONY: correlation-id
   przez Kafkę end-to-end (patrz pkt 5). ETAP 4 (logi) ZROBIONY: Loki + Promtail w compose
   (Promtail zbiera stdout wszystkich 20 kontenerów przez Docker SD — zero zmian w serwisach),
   provisioned datasource Loki w Grafanie obok Prometheusa. Spłata cid: `{service=~".+"} |=
   "<cid>"` grepuje jedno żądanie po wszystkich serwisach naraz — zweryfikowane live (jeden cid
   → linie z security I email w jednym zapytaniu). ETAP 5 ZROBIONY (2026-07-07/3): dashboard „Serwisy — HTTP, JVM i logi”
   (zmienna per serwis: RPS/czasy/5xx/heap/wątki + panel logów Loki {service="$svc"} +
   rząd ręcznych eksporterów paddock/race-sim), agent OTel dopięty do OSTATNICH dwóch
   JVM-ów (email, formula — Tempo widzi spany, formula nawet JDBC), alerty Prometheusa
   (TargetDown/Http5xxBurst/HostMemoryHigh — widoczne w /alerts i Grafanie; Alertmanager
   = produkcja); OTel+Tempo (waterfall spanów, datasource Tempo + derived
   field z Loki po cid). CI ZROBIONE: workflow w workspace (`.github/workflows/ci.yml`)
   checkoutuje 13 sub-repo i buduje cały reaktor jednym `./mvnw clean install` (testy włącznie,
   Testcontainers gdy jest Docker) — zweryfikowane lokalnie: BUILD SUCCESS, 43 moduły, 0 porażek.
   email i paddock (samowystarczalne) mają też własne, szybkie CI. ZASTRZEŻENIE: sama komenda
   sprawdzona lokalnie, ale pierwszy run na Actions może wymagać PAT, jeśli któreś sub-repo jest
   prywatne (domyślny GITHUB_TOKEN czyta tylko publiczne repo tego samego właściciela); JDK 25
   temurin przez setup-java. ETAP 5 (traces) ZROBIONY: OTel Java agent (2.29.0 — 2.11.0 ładuje
   się na JDK 25 ale NIC nie instrumentuje) podpięty do 4 serwisów JVM przez JAVA_TOOL_OPTIONS +
   wolumen (bez rebuildu), eksport do Tempo, datasource Tempo w Grafanie (z jumpem do logów Loki).
   Zweryfikowane live: upload → trace `[memes, security]`, odczyt komentarzy → `[comments, memes,
   security]`. ~~LUKA: saga usuwania konta nie linkuje się w jeden trace~~ — ZAMKNIĘTE (2026-07-07):
   outbox niesie teraz też W3C `traceparent` (kolumna V16, przechwyt z aktywnego spanu przez OTel
   API, które agent mostkuje); pooler odtwarza ten span jako rodzica przed publikacją, więc agent
   wstrzykuje `traceparent` KONTYNUUJĄCY trace. Dowód live: usunięcie konta = JEDEN trace w Tempo
   przez security, memes, comments, user-collections i email. E2E W CI ZROBIONE (2026-07-07):
   drugi job `e2e` w workflow workspace — te same specyfikacje Gherkina przez prawdziwe Chromium
   (run-e2e.sh: jar w env test + Vite + cucumber-js/Playwright, passkeys na wirtualnym
   authenticatorze włącznie); buduje tylko domknięcie -am jara security, cache npm po lockfile,
   logi serwisu/UI jako artefakt przy porażce. Pierwszy run: ZIELONY (reactor+e2e success).
   KEYCLOAK (2026-07-07): walidator `aud` nauczony kształtu tablicowego (string == clientId LUB
   tablica zawierająca clientId z `azp` wskazującym nas — OIDC Core 3.1.3.7; obce azp odrzucane),
   2 testy wire; ZWERYFIKOWANE LIVE pełnym headless dance z realnym Keycloakiem 26 (authorize →
   formularz → code → wymiana PKCE → sesja → /me). Kontener Keycloaka NIE został w compose
   (decyzja usera: dowód skonsumowany, waga zbędna); przepis + gotchas (KC_HOSTNAME przypina iss;
   aud-array) w docs/oauth-providers.md. KOSMETYKA DOMKNIĘTA (2026-07-07): dashboardy per serwis
   + panel logów + alerty zrobione (sesja równoległa: „Serwisy — HTTP, JVM i logi",
   alert-rules.yml, [trace=] we wzorcach WSZYSTKICH serwisów); do tego „Stack — dostępność
   i zdrowie" (metryka `up` jednolicie dla 11 targetów + panel warn/error z Loki), **derived
   field Loki→Tempo** (klik w `trace=<id>` w logu otwiera waterfall — zweryfikowane live: id
   z linii security rozwiązuje się w Tempo) i user-collections w rzędzie ręcznych eksporterów.
   OBSERVABILITY: TEMAT ZAMKNIĘTY W CAŁOŚCI.
   JAKOŚĆ UI (2026-07-07/4, „porób testy e2e, potestuj UI, porefactoruj"): (1) refaktor
   security-ui pod zieloną siatką — 646-liniowy App.tsx rozcięty na ekrany prezentacyjne
   (AccountScreen/MfaScreen/EntryScreens + lib.ts), stan i zachowanie w App, testidy nietknięte;
   tsc czysty, 36/36 e2e przed I po. (2) memes-ui dostał PIERWSZĄ suitę przeglądarkową: 5
   scenariuszy cucumber-js+Playwright na realnym trio security(test env)+memes(H2)+comments(H2),
   porty omijają stack dockera; konta/seed przez API, UI klikany tylko w to, o czym scenariusz;
   po drodze aria-labels na strzałkach głosów (a11y), testid score, vite proxy z env, h2 w
   comments test→runtime (real jar wstaje bez bazy). (3) job e2e w CI prowadzi OBA UI (wspólny
   Chromium, cache po obu lockfile'ach) — run zielony: reactor+e2e success.
3. ~~**Odświeżanie linku federacyjnego przy change-email**~~ — ZROBIONE (2026-07-07), i głębiej niż
   sądziliśmy: „re-linkuje się przy następnym logowaniu" było ZŁUDZENIEM — provider zgłasza swój
   własny (stary) adres, więc auto-link nigdy nie znalazłby przeniesionego konta (a mógłby znaleźć
   obcego, kto zarejestruje zwolniony adres). `ConfirmEmailChange` PRZEPINA teraz linki
   (`relinkAll` — subject jest trwały, to ta sama osoba); reguła w spec odwrócona na „FEDERATED
   LINKS follow the account". PRZY OKAZJI załatana podatność tej samej klasy co czynniki/kody:
   `DeleteAccount` nie czyścił `federated_identities` (bez FK) — stały link pozwalałby staremu
   właścicielowi wejść Google'em na konto następcy adresu; teraz `unlinkAll` przed usunięciem
   usera. 180 testów + reactor CI zielone.
4. ~~**Strona konsumencka podłogi MFA**~~ — ZROBIONE (2026-07-07): niedopełniony uprzywilejowany
   jest u konsumentów obsługiwany jak zwykły USER (role MODERATOR/ADMIN zdjęte w bramie —
   `Caller.withMfaFloor`, bliźniaki memes/comments; jedno miejsce per serwis, każdy istniejący
   check ról egzekwuje podłogę bez zmian per-endpoint; fail-closed przy braku pola). Kluczowy
   brakujący klocek: token NIE niósł werdyktu — mint w security stempluje teraz claim
   `mfaCompliant` (wyliczony w chwili mintu, ten sam trade-off co reszta claimów), więc konsumenci
   offline (comments) widzą podłogę bez wołania `/me`; memes (introspekcja) czyta pole z `/me`.
   Test wire w security przybija claim=false dla świeżego tokenu niedopełnionego moderatora;
   testy bram po obu stronach. paddock POZA zakresem — jego ADMIN to rola członkostwa serwera
   gry (własna domena), nie rola security. 180+35+22 zielone, reactor CI zielony.
5. ~~**Trace correlation-id przez Kafkę**~~ — ZROBIONE I ZWERYFIKOWANE LIVE (2026-07-07):
   cid jedzie nagłówkiem Kafki `X-Correlation-Id` przez WSZYSTKIE granice frameworków.
   Producent (security, Micronaut): outbox trzyma cid w kolumnie (V14), poller wysyła go
   nagłówkiem. Konsumenci przywracają cid do MDC: memes/comments (Spring, `@Header`), security
   (`@MessageHeader`), email (Quarkus, `IncomingKafkaRecordMetadata` + `Message<String>` +
   ręczny ack; log `%X{cid}`). Potwierdzenia sagi niosą cid dalej (helper `KafkaTracing`,
   bliźniak w memes/comments). **Bug złapany live**: MDC nie przechodzi przez wątki Micronauta
   (filtr na event-loopie, outbox na wątku `@ExecuteOn`) — cid czytany teraz z atrybutu żądania
   (`ServerRequestContext`), który Micronaut propaguje. Dowód: rejestracja z `X-Correlation-Id`
   → ten sam cid w logu email; usunięcie konta → ten sam cid w memes+comments (saga a941e7a5).
   email dostał brakujący filtr/log (miał 0 cid). ZOSTAŁO (opc.): async SMTP w email biegnie na
   innych wątkach Mutiny — głębokie logi dispatchera wymagałyby smallrye-context-propagation.
6. ~~**Sprzątanie po delete-account**~~ — ZROBIONE (2026-07-07): `DeleteAccount` czyści teraz
   `enrolled_factors` i `recovery_codes` PRZED usunięciem usera (podejście hexagonalne przez porty,
   jak `revokeAllSessions`: `RecoveryCodeRepository` dostał `removeAll`, bliźniak istniejącego w
   repo czynników; JDBC reużywa sprawdzonego `deleteByUserEmail`). Test przybija kolejność:
   sesje → czynniki → kody → user na końcu. Sekrety (materiał TOTP/WebAuthn, hasze kodów) nie
   przeżywają już konta. 77 testów zielone.

#### Plany na przyszłość (spisane)

- **Wdrożenie/orkiestracja** → [docs/deployment-plan.md](docs/deployment-plan.md):
  Compose dziś → VPS+Compose+Traefik na publikację → k3s przy piramidzie dywizji;
  Podman i pełny k8s odrzucone z uzasadnieniem (plusy/minusy + wyzwalacze przejść).
- **Go-live portalu pod kampanię IX–X 2026** → [docs/go-live-2026.md](docs/go-live-2026.md):
  ocena gotowości (funkcjonalnie TAK, brakuje `deploy/` z Etapu 1), checklist publikacji
  (SMTP = blocker #1, sekrety/URL-e, OAuth bez stub IdP, TLS, tylko portal), kosztorys
  (10–14 GB RAM; Hetzner CAX31 ~50–60 € / 3 mies. + warianty). **Target = praca zdalna
  ZA GRANICĄ (werdykt 2026-07-12)** → plan przestawiony: FAZA 0 = wdrożenie właściciela
  (docs/onboarding-guide.md), potem anglojęzyczna warstwa publiczna + wideo + `deploy/`
  jako artefakt + demo na żądanie (VPS godzinowy przed rozmową); stały 3-mies. hosting
  ZDEGRADOWANY do wariantu opcjonalnego (target lokalny / frajda).
- **Anglicyzacja docs/ — ZROBIONE (2026-07-12)**: przewodnik-juniora.md →
  `docs/onboarding-guide.md`, przewodnik.md → `docs/onboarding-guide-legacy.md`
  (archiwum), deployment-plan.md i go-live-2026.md przetłumaczone in place,
  `build_c4.py` generuje c4-architecture.md po angielsku (zregenerowane). ADR-y były
  angielskie od zawsze. Po polsku ZOSTAJĄ celowo: todo.md (backlog roboczy, nie
  wizytówka) i docs gry F1 (produkt prywatny).

#### (USER, zewnętrzne)

- **Realny Google/GitHub/…**: client-id/secret z konsoli providera → podmiana env-ów w compose
  wg microservice-security/docs/oauth-providers.md. Dev/smoke jadą na stub IdP bez tego.
- **Kasacja gałęzi remote sprzed rewrite'u**: `password:gemini-refactor`,
  `microservice-security:overnight/todo-cleanup` (klasyfikator blokuje agenta).

### Plan — kolejność realizacji (ustalona 2026-07-05) — SKONSUMOWANY

Szczegóły każdego punktu: microservice-security/todo.md (wpisy OAuth/MFA/step-up).

1. (USER) kasacja gałęzi remote sprzed rewrite'u: `password:gemini-refactor`,
   `microservice-security:overnight/todo-cleanup` (klasyfikator blokuje agenta).
2. ~~infra-up.sh buduje też jary comments/paddock~~ — ZROBIONE (2026-07-05).
3. ~~Stub IdP jako mikroserwis~~ — ZROBIONE (2026-07-05): `microservice-idp` (:8091), HS256
   id_tokeny, kody jednorazowe+PKCE; repo na GitHubie (PRIVATE — decyzja usera), spushowane.
4. ~~Port/adapter OIDC~~ — ZROBIONE: `OidcClient` (JDK HttpClient), provider = @EachProperty.
5. ~~Tożsamości federacyjne~~ — ZROBIONE: V10, `FederatedSignIn`, konta bezhasłowe.
6. ~~Przepływ /oauth/*~~ — ZROBIONE: feature (5 scen.) + OauthFlowHttpTest + smoke PASS live.
7. ~~Łączenie kont a/b/c~~ — ZROBIONE (auto-link / przejęcie squattera / podpowiedź w mailu).
8. ~~UI galerii: przycisk Google~~ — ZROBIONE (token wraca fragmentem, błąd jako notice).
9. [MFA, PO ANALIZIE USERA] egzekutor łańcucha (hasło ALBO provider = ogniwo #1; sesja po
   ostatnim ogniwie).
10. Port kodów + adaptery email/SMS (hash, TTL, jednorazowość, SourceThrottle).
11. Enrollment per user + `PROVIDER_SATISFIES_CHAIN`.
12. (opc.) TOTP + recovery codes.
13. [STEP-UP] elewacja sesji (jednorazowa, TTL) + polityki per akcja NONE/SECOND_FACTORS/FULL_CHAIN.
14. Wpięcie: delete=FULL_CHAIN, change-password=SECOND_FACTORS, revoke-all=TBD; federacyjni
    prompt=login.
15. ~~Konsument offline JWT w memes/comments~~ — ZROBIONE (2026-07-05): brama `security.verify=offline` weryfikuje podpis EdDSA przez JWKS zamiast /me; comments biegnie offline w compose.
16. ~~Anty-enumeracja na /account/email~~ — ZROBIONE (2026-07-05): zajęty adres = 202 jak świeży, notka mailem.
17. ~~UI jako 3. wejście~~ — ZROBIONE (2026-07-05): security-ui (Angular) + cucumber-js/Playwright, 17 scenariuszy specs/ zielonych.
18. ~~(memes) flaga NSFW~~ — ZROBIONE (2026-07-05): FlagMeme (moderator-only) + ContentFlags, V3, blur w galerii.

### Kolejność większych tematów

- **Glosariusz UL (skeleton) PRZED dodawaniem use case'ów** — SKONSUMOWANE
  (2026-07-01/02): glosariusz stoi (`build_glossary.py` + `docs/glossary`,
  skanuje też warstwy BCE i memes), a nowe use case'y (verify-email, reset
  hasła, change password/email, delete account, list/revoke sessions) weszły
  już w gotowy pipeline. (Backlog use case'ów: microservice-security/todo.md.)

### W toku

- **microservice-paddock (socjale wokół gry)** — walking skeleton ZROBIONY (2026-07-04):
  vertical slices + Javalin (piąty smak) + PWA mobile-first; rejestr serwerów
  (PRIVATE/OPEN/CHAMPIONSHIP, członkostwa), „mój paddock" z żywym stanem instancji,
  wydarzenia z RSVP; tożsamość przez introspekcję w security; Postgres+Flyway (H2 bez
  DB_URL); wpięty w compose (:8086). Backlog w microservice-paddock/todo.md (wydarzenia
  wywiedzione ze stanu gry, feed aktywności z powtórkami, rejestr→provision, powiadomienia).

### Konfiguracja — drabinka i profile (werdykty właściciela, 2026-08-23)

**AKTUALIZACJA 2026-09-05 (Robert: „przegiąłem pałę z configiem"):** taksonomia klas z tej rundy
została odchudzona. `Rebuild/Restart/LiveConfigKey`, `*ConfigSource` i `ConfigRequirement`
skasowane; zostały porty `Restart/LiveConfigPort`, dekorator `CachingLiveConfigPort` i
`ConfigLadder` jako KONTRAKT (`ConfigLadder.of(key, gate, Rung.live(..), Rung.restart(..),
Rung.rebuild(default))` — dowolny dobór szczebli, zawsze zakończony Rebuild; wariant
„obowiązkowa" odpada). Prawa (zła property = odmowa startu, zły wiersz = warn + szczebel
niżej, kształt drabinki) żyją w `config` i mają od dziś CI (config, password). `password-ladder`
skasowany — live config to zamówienie produktu: `microservice-security/security-custom/
custom-min-password-length`; bramka admina to `security-roles`, klej HTTP `security-http`.
Poniższe werdykty o precedencji, meta-konfiguracji, profilach i bezpieczniku credentiali
pozostają w mocy.

**AKTUALIZACJA 2026-09-06 (Robert: „zaciągać cały config z bazy i nadpisywać wg drabinki"):**
poziom live to JEDEN snapshot tabeli `security_settings` co TTL (`SnapshotLiveConfigPort` w
`config`, zastąpił `CachingLiveConfigPort` per klucz; zapis odświeża snapshot własnej instancji,
nieczytelna baza trzyma ostatni snapshot; TTL Restart+Rebuild, compose 1 s). Tekst parsowany na
szczeblu (`Rung.live/restart(port, Parse::integer)`), odmowa raz w logu per wiersz. Każdy klucz ma
live/restart/rebuild → „zamówienia" na live nie istnieją: `security-custom`, `security-roles`,
`security-http` rozpuszczone w domain/config/system/application/infrastructure (reguła: 3–5 warstw),
`password-application` skasowany, klucze przy rekordach `password-config` (`MinLength.KEY`).
Odrzucone: rekord jako drabinka, `record MinLength(RungLadder<Integer>)`, TTL na poziomie Live.

**DOPISEK 2026-09-06 (wieczór, po „wysil się"):** kontrakt `ConfigValue<T>` w `config` (`key()`, `value()`,
`defaultValue()`, `holding(T)` = konstruktor jako bramka) + prawa w każdej bibliotece pilnujące statyków
`KEY`/`DEFAULT` (kompilator nie wymusi statyków; refleksja w produkcji ODRZUCONA). `Configuration(snapshot,
properties)` w `config` deklaruje drabinkę z samej wysyłanej reguły: `liveOver(MinLength.DEFAULT)` = trzy szczeble,
`ConfigLadder<MinLength>`; `boundOver(MaxFailures.DEFAULT)` = property nad domyślną, rozstrzygnięte na starcie,
zwraca rekord. Parser z typu wartości (`Parse.forType`: Integer/Boolean/String/enum). Agregaty security-config
rozbite na VO per klucz (brute-force 5, mfa 8), walidności tokenów pod kontraktem w domenie (domena zależy od
`config` tylko przez interfejs), step-up = katalog `StepUpAction` (enum z kluczem i domyślną per konstanta,
`StepUpFor` bez statyków, polityka kompletna z konstrukcji, nieznana akcja = 400 UNKNOWN_ACTION).


Zrobione tego dnia (config, password, microservice-security, microservice-email,
portal: memes/comments/offboarding/user-collections, compose oba, k8s/base):

- **Taksonomia nazw = koszt zmiany** (komplet 2): `RebuildConfigKey` / `RestartConfigKey` /
  `LiveConfigKey`, źródła `Rebuild/Restart/LiveConfigSource`, porty `Restart/LiveConfigPort`,
  dekorator `CachingLiveConfigPort`, fabryki drabinki `ConfigLadder.live/restart` (poziom =
  najwyższy dostępny szczebel). Port mówi semantykę (koszt zmiany), adapter technologię.
- **Prawo precedencji**: wygrywa źródło wiązane najpóźniej; rozstrzygnięcie jest funkcją
  odczytu, nie mutacją; kolejność szczebli NIEREPREZENTOWALNA w API; default obowiązkowy,
  walidowany zachłannie; bramka pomija nielegalny szczebel z logiem; app.props ≡ env vars
  (jeden szczebel Restart — mini-drabinką env>yml rządzi framework, nie my).
- **`ConfigRequirement`** (wariant B): klucz obowiązkowy TYLKO z restart-source, bez defaultu,
  zachłanny resolve w composition root; mandatory-z-bazy i mandatory-hardcoded celowo
  niereprezentowalne (bootstrap + nierestartowalna flota / stała). Hybryda „wymagane w props
  + żywe nadpisanie z DB" = requirement pod drabinką, gdy zajdzie potrzeba.
- **Meta-konfiguracja szczebel niżej** — NIEAKTUALNE od 2026-09-06: TTL snapshotu ustawień
  SKASOWANY (łamał zasadę Newmana — legitymizował zapis do tabeli obok API); snapshot brany przy
  starcie (`@Context`) i po każdym zapisie admina, nigdy z zegara.
- **Klucze po kropkach**: `security.password.policy.min.length` (preferencja właściciela).
- **Baza/profil ortogonalne do drabinki**: bazowy plik = inwarianty serwisu, profil = decyzje
  środowiska; test: „różnica między środowiskami to bug czy decyzja?".
- **Strażnik profilu (default-deny)**: odmowa startu bez dokładnie jednego z {dev,test,prod}
  na ścieżce PRODUKCYJNEJ (main / start kontenera); testy wchodzą inną ścieżką i przechodzą.
  Smaki: Micronaut security = statyczny guard w App.main (bean-graf umierał na wstrzykiwaniu
  ZANIM bean-strażnik przemówił — listener offboardingu aktywny poza test bez DataSource);
  Quarkus email = @Observes StartupEvent, tryb NORMAL wymaga jawnego QUARKUS_PROFILE (compose
  i k8s deklarują prod, który dotąd był domyślny po cichu); Spring memes/comments = listener
  dodany w main; Helidon offboarding/user-collections = COLLECTIONS_PROFILE / OFFBOARDING_PROFILE
  sprawdzane na czele main. Compose i k8s/base niosą profile jawnie.
- **Bezpiecznik credentiali** (security): pod zadeklarowanym prod `CredentialsFuse` (@Context,
  @Requires(env="prod")) żąda jawnego hasła datasource i odrzuca dev-defaulty {postgres, secret};
  nierozwiązywalny placeholder ${DB_PASSWORD} = „nieustawione" z komunikatem operatorskim.
  Reguła: default wolno dać, gdy nie jest sekretem I nie może po cichu zadziałać w złym środowisku.
- **Prawo prawdomówności portów** (`ConfigPortsTellTheTruthTest`, obok StoresWithADeadline…):
  implementacje RestartConfigPort nie widzą bazy, implementacje LiveConfigPort nie czytają
  Environment — skan źródeł, bo kompilator semantyki kosztu zmiany nie sprawdzi.
- **Vault/Config Server** (SMiA): to transport/właściciel szczebli, nie nowy szczebel — config
  server bez refresha = Restart scentralizowany, z busem = Live push, Vault = Requirement jako
  usługa + rotacja (strona trzecia przecina samoodniesienie credentiali).

OTWARTE po tej rundzie:
- ADR o taksonomii Rebuild/Restart/Live + strażnikach (spisać w konwencji repo — właściciel).
- Stuby Pythona (image-encoder, idp, sms, push) bez strażnika profilu — zdecydować, czy go chcą.
- InMemoryProcessedOutcomes nie istnieje: start security poza test bez DataSource umiera na
  wstrzykiwaniu (dziś maskowane przez guard w main) — rozważyć twina albo @Requires dla listenera.
- Rozszerzenia taksonomii na przyszłość (slajd, nie kod): zasięg per rola/tenant, kierunek
  nadpisania (tylko zaostrzanie), push zamiast TTL-pull.
