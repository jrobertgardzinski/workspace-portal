Feature: Deleting a COMMENT

  A COMMENT belongs to its author: the author may take their own words down, a
  stranger may not, and a MODERATOR may take down anyone's. Whoever saved the
  COMMENT is told that it is gone, so that nobody's list points at nothing.

  Background:
    Given a USER

  Rule: The author takes their own COMMENT down; a stranger cannot

    Example:
      Given the USER's COMMENT "Skasuje sam" under the known MEME
      When another USER tries to delete that COMMENT
      Then the deletion is refused as not-theirs
      And nothing is announced to the collections service
      When the USER deletes that COMMENT
      Then the THREAD of the known MEME is empty
      And the collections service is told which COMMENTS went

  Rule: A MODERATOR takes down anyone's COMMENT

    Example:
      Given the USER's COMMENT "Ktos to zdejmie" under the known MEME
      When a MODERATOR deletes that COMMENT
      Then the THREAD of the known MEME is empty
      And the collections service is told which COMMENTS went
