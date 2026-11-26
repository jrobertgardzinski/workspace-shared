package com.jrobertgardzinski.orchestration.test;

import com.jrobertgardzinski.orchestration.AllOrNothing;
import com.jrobertgardzinski.orchestration.StepByStep;
import com.jrobertgardzinski.orchestration.Transactions;

/** A tiny portal for the tests: memes, their events, and one scenario of each kind that writes. */
final class Memes {

    private Memes() {
    }

    record Meme(String id, String status) {
    }

    sealed interface MemeEvent {

        String memeId();

        record MemePublished(String memeId) implements MemeEvent {
        }

        record MemeModerated(String memeId) implements MemeEvent {
        }
    }

    /** Saves the meme and announces it, in one transaction. */
    static final class PublishMeme extends AllOrNothing<String, String> {

        private final InMemoryStore<String, Meme> memes;
        private final InMemoryOutbox<MemeEvent> outbox;

        PublishMeme(InMemoryStore<String, Meme> memes, InMemoryOutbox<MemeEvent> outbox) {
            this.memes = memes;
            this.outbox = outbox;
        }

        @Override
        protected String execute(String memeId) {
            memes.put(memeId, new Meme(memeId, "AWAITING_MODERATION"));
            outbox.append(new MemeEvent.MemePublished(memeId));
            return memeId;
        }
    }

    /** The next scenario, started by MemePublished. */
    static final class ModerateMeme extends AllOrNothing<String, Void> {

        private final InMemoryStore<String, Meme> memes;
        private final InMemoryOutbox<MemeEvent> outbox;

        ModerateMeme(InMemoryStore<String, Meme> memes, InMemoryOutbox<MemeEvent> outbox) {
            this.memes = memes;
            this.outbox = outbox;
        }

        @Override
        protected Void execute(String memeId) {
            memes.put(memeId, new Meme(memeId, "MODERATED"));
            outbox.append(new MemeEvent.MemeModerated(memeId));
            return null;
        }
    }

    /**
     * Uploads the image, then saves the meme: two steps, each committing alone. A crash between them
     * leaves an image without a meme, which {@link CleanUpOrphanImages} removes. The upload keeps a
     * fixed name (the meme's id), so running it twice changes nothing.
     */
    static final class UploadThenSave extends StepByStep<String, String> {

        private final Transactions transactions;
        private final InMemoryStore<String, String> images;
        private final InMemoryStore<String, Meme> memes;

        UploadThenSave(Transactions transactions, InMemoryStore<String, String> images, InMemoryStore<String, Meme> memes) {
            this.transactions = transactions;
            this.images = images;
            this.memes = memes;
        }

        @Override
        protected String execute(String memeId) {
            transactions.inTransaction(() -> {
                images.put(memeId, "bytes of " + memeId);
                return null;
            });
            transactions.inTransaction(() -> {
                memes.put(memeId, new Meme(memeId, "PUBLISHED"));
                return null;
            });
            return memeId;
        }
    }

    /** The clean-up the clock fires: an image whose meme never got saved is removed. */
    static final class CleanUpOrphanImages extends AllOrNothing<Void, Integer> {

        private final InMemoryStore<String, String> images;
        private final InMemoryStore<String, Meme> memes;

        CleanUpOrphanImages(InMemoryStore<String, String> images, InMemoryStore<String, Meme> memes) {
            this.images = images;
            this.memes = memes;
        }

        @Override
        protected Integer execute(Void nothing) {
            int removed = 0;
            for (String memeId : images.snapshot().keySet()) {
                if (memes.find(memeId).isEmpty()) {
                    images.remove(memeId);
                    removed++;
                }
            }
            return removed;
        }
    }
}
