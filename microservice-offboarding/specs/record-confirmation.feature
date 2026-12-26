Feature: Collecting the CONFIRMATIONS — the last one settles the CASE

  Each content participant answers the PURGE with a CONFIRMATION. One early answer
  settles nothing; the last one announces the single OUTCOME security waits for:
  everything is hidden, the account may go. Nothing is erased yet — that waits for
  security's word on the ACCOUNT (settle-content.feature). A CONFIRMATION that fits
  no open CASE never rewrites an announced OUTCOME: a stray changes nothing, and a
  late echo of a CASE the portal gave up on has the content restored once more.

  Rule: An early CONFIRMATION announces nothing yet

    Example:
      Given security announced that alice@example.com requested deletion
      When memes confirms its PURGE for alice@example.com
      Then no OUTCOME is announced yet

  Rule: The last CONFIRMATION announces the portal purged

    Example:
      Given security announced that alice@example.com requested deletion
      And memes confirmed its PURGE for alice@example.com
      And comments confirmed its PURGE for alice@example.com
      When collections confirms its PURGE for alice@example.com
      Then the portal announces the content of alice@example.com purged

  Rule: The last CONFIRMATION erases nothing — the account may still turn out to stay

    Example:
      Given security announced that alice@example.com requested deletion
      And memes confirmed its PURGE for alice@example.com
      And comments confirmed its PURGE for alice@example.com
      When collections confirms its PURGE for alice@example.com
      Then no ERASURE is commanded yet

  Rule: A CONFIRMATION may echo the PURGE command it answers

    Example:
      Given security announced that alice@example.com requested deletion
      And memes confirmed its PURGE for alice@example.com
      And comments confirmed its PURGE for alice@example.com
      When collections confirms its PURGE for alice@example.com echoing the PURGE command
      Then the portal announces the content of alice@example.com purged

  Rule: A CONFIRMATION for nobody's CASE is a stray, not an error

    Example:
      When memes confirms its PURGE for nobody@example.com
      Then no OUTCOME is announced yet

  Rule: A late CONFIRMATION cannot rewrite an announced failure

    Example:
      Given security announced that alice@example.com requested deletion
      And the PURGE deadline passed and every retry was exhausted
      When every content service confirms its PURGE for alice@example.com echoing the PURGE command the portal gave up on
      Then the portal never announces the content of alice@example.com purged
      And the portal commands the content of alice@example.com RESTORED 4 times

  Rule: A CONFIRMATION from a closed CASE does not touch a new one

    Example:
      Given security announced that alice@example.com requested deletion
      And the PURGE deadline passed and every retry was exhausted
      And security announces another deletion request for alice@example.com
      When every content service confirms its PURGE for alice@example.com echoing the PURGE command the portal gave up on
      Then the portal never announces the content of alice@example.com purged
      And the portal commands the content of alice@example.com RESTORED 1 times
