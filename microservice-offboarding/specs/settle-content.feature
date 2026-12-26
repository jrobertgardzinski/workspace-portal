Feature: Settling the CONTENT — it follows the ACCOUNT

  With everything hidden, security deletes the account and says that it is gone, or
  could not and says that it stays. The hidden content follows: ERASURE when the
  account is gone, RESTORATION when it stays. Nothing is erased before that word, so
  an account that could not be deleted never loses its content.

  Background:
    Given security announced that alice@example.com requested deletion choosing memes=DELETE and comments=ANONYMIZE_AUTHOR
    And memes confirmed its PURGE for alice@example.com
    And comments confirmed its PURGE for alice@example.com
    And collections confirmed its PURGE for alice@example.com

  Rule: The account is gone, so the content is erased

    Example:
      When security says the account of alice@example.com is gone
      Then the portal commands the ERASURE of the content of alice@example.com
      And the ERASURE command carries the choices memes=DELETE and comments=ANONYMIZE_AUTHOR

  Rule: The account stays, so the content comes back

    Example:
      When security says the account of alice@example.com stays
      Then the portal commands the content of alice@example.com RESTORED 1 times
      And no ERASURE is commanded yet

  Rule: The first word on the ACCOUNT is final

    Example:
      When security says the account of alice@example.com is gone
      And security says the account of alice@example.com stays
      Then the portal commands the content of alice@example.com RESTORED 0 times
