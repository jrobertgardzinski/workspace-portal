Feature: One address — and only the portal's own paths behind it
  Everything a browser needs is under /api on the page's own address. What the services keep for
  each other and for the operator (metrics, health, lookups) has no public path.

  Scenario Outline: <path> is not reachable from outside
    When somebody asks the portal for "<path>"
    Then the answer is <status>

    Examples:
      | path                                 | status |
      | /api/metrics                         | 404    |
      | /api/actuator/health                 | 404    |
      | /api/users                           | 404    |
      | /api/nothing-like-this               | 404    |
      | /api/memes/../actuator/health        | 400    |
      | /api/memes/%2e%2e/actuator/health    | 400    |
      | /api/memes/..;/actuator/health       | 400    |
