-- processed_offboarding_outcomes is the orchestration runner's Inbox now: the runner notes a
-- message's id in the step's own transaction, and an id is all it has. The outcome's type was
-- written beside it by the listener and never read by anyone.
alter table processed_offboarding_outcomes drop column outcome_type;
