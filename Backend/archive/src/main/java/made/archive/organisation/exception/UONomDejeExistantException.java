package made.archive.organisation.exception;

public class UONomDejeExistantException extends RuntimeException
{
    public UONomDejeExistantException(String nom)
    {
        super("Une unite organisationnelle du nom " + nom + " existe deja");
    }
    
}
