@undeletable-account
Feature: An account that cannot be deleted — it is handed back with everything in it

  The portal hides a leaver's content first and destroys it only when the account is really
  gone. This is the scenario that order exists for. Every content service does its part: the
  meme, the comment and the favourite are hidden. Then the last step fails, the deletion of the
  account itself. Nothing has been destroyed yet, so nothing is lost: the portal hears that the
  account stays and gives everything back.

  A participant's outage (participant-outage.feature) ends the same way for the person, by
  another road: there the PORTAL gives up, after minutes of waiting for a silent service. Here
  nobody waits for a timeout. The verdict comes as soon as the deletion has failed, and what
  brings the content back is security's answer that the account stays, a message no other
  scenario sends over the real broker.

  The failure is staged where it would happen: in security's own database, where a trigger holds
  the deletion of this one account for half a minute and then refuses it. The hold is what lets
  the scenario SEE the content hidden before it comes back. This changes real infrastructure, so
  like @outage this feature stays out of the default suite and runs only through
  ../e2e-saga-outage.sh.

  Scenario: When the account itself cannot be deleted, it is handed back with its content
    Given a signed-in user with a meme, a comment and a favourite
    And their account cannot be deleted
    When the user asks for their account to be deleted
    Then their meme disappears from the gallery
    And their comment disappears from the thread entirely
    And their list of favourites is empty
    When the portal gives up on deleting the account
    Then the account is handed back: signing in works again
    And a mail apologises that the deletion could not be completed
    And their meme is back in the gallery
    And their comment is back in the thread
    And their favourite is back on their list
