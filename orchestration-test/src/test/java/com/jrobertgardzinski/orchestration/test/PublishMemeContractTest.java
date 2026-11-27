package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.test.Memes.Meme;
import com.jrobertgardzinski.orchestration.test.Memes.MemeEvent;

import java.util.List;

/** The AllOrNothing contract on a scenario that saves and announces: how a service uses it. */
class PublishMemeContractTest extends AllOrNothingContract<String, String> {

    private final FakeTransactions transactions = new FakeTransactions();
    private final InMemoryTable<String, Meme> memes = new InMemoryTable<>(transactions);
    private final InMemoryBroker<MemeEvent> broker = new InMemoryBroker<>(MemeEvent::memeId);
    private final InMemoryOutbox<MemeEvent> outbox = new InMemoryOutbox<>(transactions, broker);

    @Override
    protected FakeTransactions transactions() {
        return transactions;
    }

    @Override
    protected AllOrNothing<String, String> orchestration() {
        return new Memes.PublishMeme(memes, outbox);
    }

    @Override
    protected String input() {
        return "meme-1";
    }

    @Override
    protected Object state() {
        return List.of(memes.snapshot(), outbox.sent(), broker.pending());
    }
}
