@microservices
Feature: Part of the portal is down — the rest stays open
  What several services buy over one process: when the comments or the favourites stop answering,
  people still browse the gallery, and the page says what is missing instead of looking empty.

  # @microservices: a single process has no part that can be stopped, so other deployments skip this.
  # These scenarios stop a real compose container; the After hook starts it again.

  Scenario: Memes are still there when the comments are down
    Given a meme has been uploaded by someone
    And the comments are down
    When the visitor opens the gallery
    And opens the meme
    Then the page says the comments are unavailable

  Scenario: The wall still opens when the favourites are down
    Given a meme has been uploaded by someone
    And a verified account exists
    And the favourites are down
    When the visitor opens the gallery
    And signs in with that account
    Then the meme's tile is on the wall
    When switch to the favourites wall
    Then the page says the favourites could not be reached
